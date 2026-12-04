package io.github.open_policy_agent.opa.bundle;

import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Parse;
import org.snakeyaml.engine.v2.events.AliasEvent;
import org.snakeyaml.engine.v2.events.CollectionStartEvent;
import org.snakeyaml.engine.v2.events.DocumentStartEvent;
import org.snakeyaml.engine.v2.events.Event;
import org.snakeyaml.engine.v2.events.NodeEvent;
import org.snakeyaml.engine.v2.events.ScalarEvent;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * Reads a YAML document into the value OPA hashes it as when signing a bundle.
 *
 * <p>OPA reads a structured bundle file that is not valid JSON with {@code util.Unmarshal}, which
 * converts the YAML to JSON with go-yaml v3 (OPA's {@code internal/yaml}, since v1.22.0) and decodes
 * that. YAML libraries disagree widely on how they resolve plain scalars, so only the event stream
 * comes from snakeyaml-engine; everything after it is a port of go-yaml v3.0.6's node building and
 * decoding and of {@code internal/yaml}'s normalization: tag resolution ({@code 0x10}, {@code 017},
 * {@code 1_000}, {@code ~}), merge keys, last-wins duplicate keys, alias limits, and how non-string
 * mapping keys become JSON object keys. {@code yaml-digest-cases.txt}, generated from OPA, checks
 * the result case by case.
 *
 * <p>The result uses the types {@link SignatureHasher}'s canonical walk expects: {@code Map<String,
 * Object>}, {@code List<Object>}, {@code String}, {@code Boolean}, {@code null} and {@link
 * SignatureHasher.NumberLiteral}, with numbers formatted as Go's {@code encoding/json} writes them.
 *
 * <p>Explicitly tagged {@code !!timestamp} scalars are rejected rather than read: OPA rewrites them
 * in RFC 3339 form, which this does not reproduce, so such a document fails to hash instead of
 * hashing differently.
 */
final class GoYaml {

  private static final String STR = "!!str";
  private static final String INT = "!!int";
  private static final String FLOAT = "!!float";
  private static final String BOOL = "!!bool";
  private static final String NULL = "!!null";
  private static final String TIMESTAMP = "!!timestamp";
  private static final String BINARY = "!!binary";
  private static final String MERGE = "!!merge";
  private static final String SEQ = "!!seq";
  private static final String MAP = "!!map";
  private static final String LONG_TAG_PREFIX = "tag:yaml.org,2002:";

  /** go-yaml's {@code yamlStyleFloat}. */
  private static final Pattern YAML_STYLE_FLOAT =
      Pattern.compile("[-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?");

  /** What Go's {@code strconv.ParseFloat} accepts for a scalar that starts with a dot. */
  private static final Pattern DOT_FLOAT = Pattern.compile("\\.[0-9]+([eE][-+]?[0-9]+)?");

  private static final Map<String, Resolved> RESOLVE_MAP = new HashMap<>();

  static {
    for (String s : List.of("true", "True", "TRUE")) {
      RESOLVE_MAP.put(s, new Resolved(BOOL, Boolean.TRUE));
    }
    for (String s : List.of("false", "False", "FALSE")) {
      RESOLVE_MAP.put(s, new Resolved(BOOL, Boolean.FALSE));
    }
    for (String s : List.of("", "~", "null", "Null", "NULL")) {
      RESOLVE_MAP.put(s, new Resolved(NULL, null));
    }
    for (String s : List.of(".nan", ".NaN", ".NAN")) {
      RESOLVE_MAP.put(s, new Resolved(FLOAT, Double.NaN));
    }
    for (String s : List.of(".inf", ".Inf", ".INF", "+.inf", "+.Inf", "+.INF")) {
      RESOLVE_MAP.put(s, new Resolved(FLOAT, Double.POSITIVE_INFINITY));
    }
    for (String s : List.of("-.inf", "-.Inf", "-.INF")) {
      RESOLVE_MAP.put(s, new Resolved(FLOAT, Double.NEGATIVE_INFINITY));
    }
    RESOLVE_MAP.put("<<", new Resolved(MERGE, "<<"));
  }

  /**
   * The document is already fully buffered and bounded by the bundle's {@code max_size_bytes}, so
   * snakeyaml-engine's own 3 MB input cap would only reject legitimate data files.
   */
  private static final LoadSettings SETTINGS =
      LoadSettings.builder().setCodePointLimit(Integer.MAX_VALUE).build();

  /** Marks a string-keyed mapping key that decodes to null, which go-yaml leaves out. */
  private static final Object SKIP = new Object();

  private int decodeCount;
  private int aliasCount;
  private int aliasDepth;
  private int depth;
  private final Set<Node> activeAliases = Collections.newSetFromMap(new IdentityHashMap<>());
  /** go-yaml's {@code decoder.mergedFields}: keys a merge must not overwrite, or null outside one. */
  private Set<Object> mergedFields;

  private GoYaml() {}

  /**
   * Read the first document in {@code content} as OPA does. The rest of the stream must still
   * parse, and a stream with no document reads as {@code null}.
   *
   * @throws IOException if the input is not YAML OPA can read
   */
  static Object read(byte[] content) throws IOException {
    try {
      Node root = firstDocument(text(content));
      if (root == null) {
        return null;
      }
      normalize(root, Collections.newSetFromMap(new IdentityHashMap<>()));
      GoYaml decoder = new GoYaml();
      decoder.count(); // the document node
      return jsonable(decoder.value(root));
    } catch (YamlEngineException | YamlError e) {
      throw new IOException("yaml: " + e.getMessage(), e);
    } catch (RuntimeException e) {
      // A parser bug fails verification as a malformed document does, rather than escaping hash().
      throw new IOException("yaml: cannot read the document: " + e, e);
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Building nodes from events, as go-yaml's parser does
  // ---------------------------------------------------------------------------------------------

  private enum Kind {
    SCALAR,
    SEQUENCE,
    MAPPING,
    ALIAS
  }

  /** go-yaml's {@code yaml.Node}, reduced to what decoding reads. */
  private static final class Node {
    final Kind kind;
    String tag;
    final boolean plain;
    final String value;
    List<Node> content = new ArrayList<>();
    Node alias;

    Node(Kind kind, String tag, boolean plain, String value) {
      this.kind = kind;
      this.tag = tag;
      this.plain = plain;
      this.value = value;
    }
  }

  /**
   * Parse every document, keeping the root of the first. Anchors are not reset between documents,
   * as in go-yaml.
   */
  private static Node firstDocument(String text) throws IOException {
    try (Reader reader = new OneShortReader(text)) {
      return firstDocument(text, new Parse(SETTINGS).parseReader(reader));
    }
  }

  private static Node firstDocument(String text, Iterable<Event> events) {
    Map<String, Node> anchors = new HashMap<>();
    Deque<Node> open = new ArrayDeque<>();
    Offsets offsets = new Offsets(text);
    Node first = null;
    Node root = null;
    boolean sawDocument = false;
    for (Event event : events) {
      Node node;
      switch (event.getEventId()) {
        case DocumentStart:
          // libyaml, which go-yaml ports, reads only YAML 1.1 directives.
          ((DocumentStartEvent) event).getSpecVersion().ifPresent(version -> {
            if (version.getMajor() != 1 || version.getMinor() != 1) {
              throw new YamlError("found incompatible YAML document");
            }
          });
          root = null;
          continue;
        case DocumentEnd:
          if (!sawDocument) {
            first = root;
            sawDocument = true;
          }
          continue;
        case Scalar:
          ScalarEvent scalar = (ScalarEvent) event;
          if (scalar.isDQuoted()) {
            rejectSurrogateEscapes(scalar, text, offsets);
          }
          boolean plain = scalar.isPlain();
          String defaultTag = plain ? ("<<".equals(scalar.getValue()) ? MERGE : "") : STR;
          node = node(Kind.SCALAR, defaultTag, scalar.getTag().orElse(null), plain, scalar.getValue());
          break;
        case SequenceStart:
        case MappingStart:
          boolean sequence = event.getEventId() == Event.ID.SequenceStart;
          node =
              node(
                  sequence ? Kind.SEQUENCE : Kind.MAPPING,
                  sequence ? SEQ : MAP,
                  ((CollectionStartEvent) event).getTag().orElse(null),
                  false,
                  "");
          break;
        case SequenceEnd:
        case MappingEnd:
          open.pop();
          continue;
        case Alias:
          String name = ((AliasEvent) event).getAlias().getValue();
          node = new Node(Kind.ALIAS, "", false, name);
          node.alias = anchors.get(name);
          if (node.alias == null) {
            throw new YamlError("unknown anchor '" + name + "' referenced");
          }
          break;
        default:
          continue;
      }
      if (event instanceof NodeEvent && !(event instanceof AliasEvent)) {
        // Registered before the children are read, so a node can refer to itself.
        Node anchored = node;
        ((NodeEvent) event).getAnchor().ifPresent(anchor -> anchors.put(anchor.getValue(), anchored));
      }
      if (open.isEmpty()) {
        root = node;
      } else {
        open.peek().content.add(node);
      }
      if (node.kind == Kind.SEQUENCE || node.kind == Kind.MAPPING) {
        open.push(node);
        // Normalizing and decoding recurse, so bound the nesting as the JSON path does.
        if (open.size() > SignatureHasher.MAX_DEPTH) {
          throw new YamlError("document nesting exceeds " + SignatureHasher.MAX_DEPTH + " levels");
        }
      }
    }
    return first;
  }

  /**
   * snakeyaml-engine 3.0.1 sizes its buffer one char over the size it reads, so it can append the
   * low surrogate when a read ends on a high one, yet reads into the whole buffer: a high surrogate
   * in the last slot makes it read past the end with an IndexOutOfBoundsException. Each read here
   * stops a char short, keeping that slot free.
   */
  private static final class OneShortReader extends FilterReader {
    OneShortReader(String text) {
      super(new StringReader(text));
    }

    @Override
    public int read(char[] buffer, int offset, int length) throws IOException {
      return super.read(buffer, offset, length > 1 ? length - 1 : length);
    }
  }

  /**
   * Turns the code-point indexes of event marks into offsets into the text. Marks only move forward,
   * so each lookup resumes from the last rather than counting from the start of the document.
   */
  private static final class Offsets {
    private final String text;
    private int codePoints;
    private int chars;

    Offsets(String text) {
      this.text = text;
    }

    int of(int codePointIndex) {
      if (codePointIndex < codePoints) {
        codePoints = 0;
        chars = 0;
      }
      chars = text.offsetByCodePoints(chars, codePointIndex - codePoints);
      codePoints = codePointIndex;
      return chars;
    }
  }

  /**
   * The document as libyaml reads it: UTF-16 after its byte-order mark, otherwise strict UTF-8 (a
   * UTF-8 mark has already been stripped). Parsing this text rather than the bytes keeps event
   * marks as offsets into it.
   */
  private static String text(byte[] content) {
    if (content.length >= 2 && (content[0] & 0xFF) == 0xFE && (content[1] & 0xFF) == 0xFF) {
      return new String(content, 2, content.length - 2, StandardCharsets.UTF_16BE);
    }
    if (content.length >= 2 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xFE) {
      return new String(content, 2, content.length - 2, StandardCharsets.UTF_16LE);
    }
    try {
      return StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(content))
          .toString();
    } catch (CharacterCodingException e) {
      throw new YamlError("invalid UTF-8 in the input stream");
    }
  }

  /**
   * libyaml rejects a {@code \\u} or {@code \\U} escape of a surrogate in a double-quoted scalar,
   * even one that pairs with the next escape; snakeyaml-engine decodes them. A decoded value only
   * holds a surrogate if one was escaped or written as a supplementary character, so only then is
   * the scalar's source checked.
   */
  private static void rejectSurrogateEscapes(ScalarEvent scalar, String text, Offsets offsets) {
    String value = scalar.getValue();
    boolean surrogates = false;
    for (int i = 0; i < value.length() && !surrogates; i++) {
      surrogates = Character.isSurrogate(value.charAt(i));
    }
    if (!surrogates) {
      return;
    }
    int start = offsets.of(scalar.getStartMark().orElseThrow().getIndex());
    int end = offsets.of(scalar.getEndMark().orElseThrow().getIndex());
    String source = text.substring(start, end);
    int i = 0;
    while (i + 1 < source.length()) {
      if (source.charAt(i) != '\\') {
        i++;
        continue;
      }
      char kind = source.charAt(i + 1);
      int digits = kind == 'u' ? 4 : kind == 'U' ? 8 : 0;
      if (digits > 0 && i + 2 + digits <= source.length()) {
        long unit = parseHex(source.substring(i + 2, i + 2 + digits));
        if (unit >= 0xD800 && unit <= 0xDFFF) {
          throw new YamlError("found invalid Unicode character escape code");
        }
      }
      // Step over the escaped character too: an escaped backslash before a "u" starts no escape.
      i += 2;
    }
  }

  private static long parseHex(String digits) {
    try {
      return Long.parseLong(digits, 16);
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  /** go-yaml's {@code parser.node}: an explicit tag wins, then the default, then resolution. */
  private static Node node(Kind kind, String defaultTag, String tag, boolean plain, String value) {
    String nodeTag;
    if (tag != null && !tag.isEmpty() && !"!".equals(tag)) {
      nodeTag = shortTag(tag);
    } else if (!defaultTag.isEmpty()) {
      nodeTag = defaultTag;
    } else if (kind == Kind.SCALAR) {
      nodeTag = resolve("", value).tag;
    } else {
      nodeTag = "";
    }
    return new Node(kind, nodeTag, plain, value);
  }

  private static String shortTag(String tag) {
    return tag.startsWith(LONG_TAG_PREFIX) ? "!!" + tag.substring(LONG_TAG_PREFIX.length()) : tag;
  }

  // ---------------------------------------------------------------------------------------------
  // Normalization, as OPA's internal/yaml does before decoding
  // ---------------------------------------------------------------------------------------------

  /**
   * OPA's {@code normalize}: fold repeated merge keys into one and collapse duplicate keys to the
   * last occurrence. It also re-tags plain {@code !!timestamp} scalars as strings; {@link #resolve}
   * never resolves a plain scalar to a timestamp, which comes to the same thing, since nothing that
   * parses as a timestamp also parses as a number.
   */
  private static void normalize(Node n, Set<Node> visited) {
    if (n == null || !visited.add(n)) {
      return;
    }
    if (n.kind == Kind.MAPPING) {
      n.content = collapseMergeKeys(n.content);
      n.content = dedupeKeys(n.content);
    }
    normalize(n.alias, visited);
    for (Node child : n.content) {
      normalize(child, visited);
    }
  }

  /** OPA's {@code collapseMergeKeys}: repeated {@code <<} keys become one sequence, in order. */
  private static List<Node> collapseMergeKeys(List<Node> content) {
    int first = -1;
    List<Node> merged = new ArrayList<>();
    for (int i = 0; i + 1 < content.size(); i += 2) {
      if (!isMergeTagged(content.get(i))) {
        continue;
      }
      if (first < 0) {
        first = i;
      }
      Node value = content.get(i + 1);
      if (value.kind == Kind.SEQUENCE) {
        merged.addAll(value.content);
      } else {
        merged.add(value);
      }
    }
    if (first < 0 || merged.size() < 2) {
      return content;
    }
    List<Node> out = new ArrayList<>(content.size());
    for (int i = 0; i + 1 < content.size(); i += 2) {
      if (i == first) {
        Node sequence = new Node(Kind.SEQUENCE, SEQ, false, "");
        sequence.content = merged;
        out.add(content.get(i));
        out.add(sequence);
      } else if (!isMergeTagged(content.get(i))) {
        out.add(content.get(i));
        out.add(content.get(i + 1));
      }
    }
    return out;
  }

  private static boolean isMergeTagged(Node n) {
    return n.kind == Kind.SCALAR && MERGE.equals(n.tag);
  }

  /**
   * OPA's {@code dedupeKeys}: keep the first occurrence's position and the last occurrence's value,
   * comparing keys by the JSON object key they become, so {@code 1} and {@code "1"} collide.
   */
  private static List<Node> dedupeKeys(List<Node> content) {
    Node[] nodes = content.toArray(new Node[0]);
    Map<String, Integer> seen = new HashMap<>();
    boolean dropped = false;
    for (int i = 0; i + 1 < nodes.length; i += 2) {
      Node key = nodes[i];
      if (key.kind != Kind.SCALAR || MERGE.equals(key.tag)) {
        continue;
      }
      String id;
      try {
        id = keyString(new GoYaml().value(key));
      } catch (YamlError e) {
        continue;
      }
      if (id == null) {
        continue;
      }
      Integer previous = seen.get(id);
      if (previous != null) {
        nodes[previous] = nodes[i + 1];
        nodes[i] = null;
        nodes[i + 1] = null;
        dropped = true;
        continue;
      }
      seen.put(id, i + 1);
    }
    if (!dropped) {
      return content;
    }
    List<Node> out = new ArrayList<>(nodes.length);
    for (Node node : nodes) {
      if (node != null) {
        out.add(node);
      }
    }
    return out;
  }

  // ---------------------------------------------------------------------------------------------
  // Decoding into Go's untyped values, as go-yaml's decoder does
  // ---------------------------------------------------------------------------------------------

  /** go-yaml's alias accounting, which stops alias expansion from blowing up (billion laughs). */
  private void count() {
    decodeCount++;
    if (aliasDepth > 0) {
      aliasCount++;
    }
    if (aliasCount > 100
        && decodeCount > 1000
        && (double) aliasCount / decodeCount > allowedAliasRatio(decodeCount)) {
      throw new YamlError("document contains excessive aliasing");
    }
  }

  private static double allowedAliasRatio(int decodeCount) {
    final int low = 400_000;
    final int high = 4_000_000;
    if (decodeCount <= low) {
      return 0.99;
    }
    if (decodeCount >= high) {
      return 0.10;
    }
    return 0.99 - 0.89 * ((double) (decodeCount - low) / (high - low));
  }

  private <T> T viaAlias(Node alias, Function<Node, T> decode) {
    if (!activeAliases.add(alias)) {
      throw new YamlError("anchor '" + alias.value + "' value contains itself");
    }
    aliasDepth++;
    try {
      return decode.apply(alias.alias);
    } finally {
      aliasDepth--;
      activeAliases.remove(alias);
    }
  }

  /** Decode {@code n} into an {@code interface{}}. */
  private Object value(Node n) {
    count();
    if (++depth > SignatureHasher.MAX_DEPTH) {
      throw new YamlError("document nesting exceeds " + SignatureHasher.MAX_DEPTH + " levels");
    }
    try {
      switch (n.kind) {
        case ALIAS:
          return viaAlias(n, this::value);
        case SCALAR:
          return scalar(n);
        case SEQUENCE:
          List<Object> list = new ArrayList<>(n.content.size());
          for (Node child : n.content) {
            list.add(value(child));
          }
          return list;
        default:
          Map<Object, Object> map = new LinkedHashMap<>();
          mapping(n, map, isStringMap(n));
          return map;
      }
    } finally {
      depth--;
    }
  }

  private static Object scalar(Node n) {
    if (indicatedString(n)) {
      return n.value;
    }
    Resolved resolved = resolve(n.tag, n.value);
    return BINARY.equals(resolved.tag) ? binary((String) resolved.value) : resolved.value;
  }

  /**
   * Decode {@code n} into a mapping key of a string-keyed map. Scalars that resolve to something
   * other than a string keep their source text, and a null key is left out ({@link #SKIP}).
   */
  private Object stringKey(Node n) {
    count();
    switch (n.kind) {
      case ALIAS:
        return viaAlias(n, this::stringKey);
      case SCALAR:
        if (indicatedString(n)) {
          return n.value;
        }
        Resolved resolved = resolve(n.tag, n.value);
        if (BINARY.equals(resolved.tag)) {
          return binary((String) resolved.value);
        }
        if (resolved.value == null) {
          return SKIP;
        }
        return resolved.value instanceof String ? resolved.value : n.value;
      default:
        throw new YamlError("cannot unmarshal " + (n.kind == Kind.MAPPING ? MAP : SEQ) + " into a string key");
    }
  }

  /** go-yaml's {@code decoder.mapping}, filling {@code out}, which a merge shares with its parent. */
  private void mapping(Node n, Map<Object, Object> out, boolean stringKeys) {
    // go-yaml rejects keys that are still duplicates after OPA's dedupe: ones it could not decode.
    Set<String> keys = new HashSet<>();
    for (int i = 0; i < n.content.size(); i += 2) {
      Node key = n.content.get(i);
      if (!keys.add(key.kind + "\u0000" + key.value)) {
        throw new YamlError("mapping key \"" + key.value + "\" already defined");
      }
    }

    Set<Object> merged = mergedFields;
    mergedFields = null;
    Node mergeNode = null;
    for (int i = 0; i + 1 < n.content.size(); i += 2) {
      Node keyNode = n.content.get(i);
      if (isMerge(keyNode)) {
        mergeNode = n.content.get(i + 1);
        continue;
      }
      Object key = stringKeys ? stringKey(keyNode) : value(keyNode);
      if (key == SKIP) {
        continue;
      }
      if (merged != null) {
        if (merged.contains(key)) {
          continue;
        }
        merged.add(key);
      }
      if (key instanceof Map || key instanceof List) {
        throw new YamlError("invalid map key: " + key);
      }
      out.put(key, value(n.content.get(i + 1)));
    }
    mergedFields = merged;
    if (mergeNode != null) {
      merge(n, mergeNode, out, stringKeys);
    }
  }

  /**
   * go-yaml's {@code decoder.merge}: the merged mappings fill in keys the mapping does not set
   * itself, with earlier ones in a sequence taking precedence over later ones.
   */
  private void merge(Node parent, Node mergeNode, Map<Object, Object> out, boolean stringKeys) {
    Set<Object> saved = mergedFields;
    if (saved == null) {
      mergedFields = new HashSet<>();
      for (int i = 0; i < parent.content.size(); i += 2) {
        mergedFields.add(value(parent.content.get(i)));
      }
    }
    switch (mergeNode.kind) {
      case MAPPING:
      case ALIAS:
        if (mergeNode.kind == Kind.ALIAS && mergeNode.alias.kind != Kind.MAPPING) {
          throw wantMap();
        }
        mergeInto(mergeNode, out, stringKeys);
        break;
      case SEQUENCE:
        for (Node item : mergeNode.content) {
          Kind kind = item.kind == Kind.ALIAS ? item.alias.kind : item.kind;
          if (kind != Kind.MAPPING) {
            throw wantMap();
          }
          mergeInto(item, out, stringKeys);
        }
        break;
      default:
        throw wantMap();
    }
    mergedFields = saved;
  }

  private void mergeInto(Node n, Map<Object, Object> out, boolean stringKeys) {
    count();
    if (n.kind == Kind.ALIAS) {
      viaAlias(n, target -> {
        mergeInto(target, out, stringKeys);
        return null;
      });
    } else {
      mapping(n, out, stringKeys);
    }
  }

  private static YamlError wantMap() {
    return new YamlError("map merge requires map or sequence of maps as the value");
  }

  private static boolean isMerge(Node n) {
    return n.kind == Kind.SCALAR
        && "<<".equals(n.value)
        && (n.tag.isEmpty() || "!".equals(n.tag) || MERGE.equals(n.tag));
  }

  /** go-yaml decodes a mapping into {@code map[string]interface{}} when every key is a string. */
  private static boolean isStringMap(Node n) {
    for (int i = 0; i < n.content.size(); i += 2) {
      String tag = shortTagOf(n.content.get(i));
      if (!STR.equals(tag) && !MERGE.equals(tag)) {
        return false;
      }
    }
    return true;
  }

  /** go-yaml's {@code Node.ShortTag}. */
  private static String shortTagOf(Node n) {
    if (indicatedString(n)) {
      return STR;
    }
    if (n.tag.isEmpty() || "!".equals(n.tag)) {
      switch (n.kind) {
        case MAPPING:
          return MAP;
        case SEQUENCE:
          return SEQ;
        case ALIAS:
          return shortTagOf(n.alias);
        default:
          return resolve("", n.value).tag;
      }
    }
    return n.tag;
  }

  /** go-yaml's {@code Node.indicatedString}. */
  private static boolean indicatedString(Node n) {
    return n.kind == Kind.SCALAR
        && (STR.equals(n.tag) || ((n.tag.isEmpty() || "!".equals(n.tag)) && !n.plain));
  }

  /** Go's {@code base64.StdEncoding.DecodeString}, which skips line breaks and requires padding. */
  private static String binary(String encoded) {
    String compact = encoded.replace("\r", "").replace("\n", "");
    if (compact.length() % 4 != 0) {
      throw new YamlError("!!binary value contains invalid base64 data");
    }
    try {
      return SignatureHasher.goString(Base64.getDecoder().decode(compact));
    } catch (IllegalArgumentException e) {
      throw new YamlError("!!binary value contains invalid base64 data");
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Scalar resolution: go-yaml v3.0.6's resolve
  // ---------------------------------------------------------------------------------------------

  /** A resolved scalar: Go's {@code int} as {@link Long}, {@code uint64} as {@link BigInteger}. */
  private static final class Resolved {
    final String tag;
    final Object value;

    Resolved(String tag, Object value) {
      this.tag = tag;
      this.value = value;
    }
  }

  private static boolean resolvableTag(String tag) {
    switch (tag) {
      case "":
      case STR:
      case BOOL:
      case INT:
      case FLOAT:
      case NULL:
      case TIMESTAMP:
        return true;
      default:
        return false;
    }
  }

  /**
   * go-yaml's {@code resolve}: what a scalar means, given its tag ({@code ""} for none). An explicit
   * tag the value does not satisfy is an error, except that an integer may be tagged {@code !!float}.
   */
  private static Resolved resolve(String tag, String in) {
    if (!resolvableTag(tag)) {
      return new Resolved(tag, in);
    }
    if (TIMESTAMP.equals(tag)) {
      throw new YamlError("explicit !!timestamp tags are not supported");
    }
    Resolved resolved = resolveUntagged(tag, in);
    if (tag.isEmpty() || tag.equals(STR) || tag.equals(resolved.tag)) {
      return resolved;
    }
    if (tag.equals(FLOAT) && resolved.value instanceof Long) {
      return new Resolved(FLOAT, ((Long) resolved.value).doubleValue());
    }
    throw new YamlError(
        "cannot decode " + resolved.tag + " `" + in + "` as a " + tag);
  }

  private static Resolved resolveUntagged(String tag, String in) {
    char hint = in.isEmpty() ? 'N' : hint(in.charAt(0));
    if (hint == 0 || STR.equals(tag)) {
      return new Resolved(STR, in);
    }
    Resolved known = RESOLVE_MAP.get(in);
    if (known != null) {
      return known;
    }
    if (hint == '.') {
      // Go's ParseFloat, unlike the integer path below, sees the underscores.
      String digits = in.replace("_", "");
      if (underscoreOk(in) && DOT_FLOAT.matcher(digits).matches()) {
        Double value = finiteDouble(digits);
        if (value != null) {
          return new Resolved(FLOAT, value);
        }
      }
    } else if (hint == 'D' || hint == 'S') {
      String plain = in.replace("_", "");
      BigInteger integer = parseInt(plain, 0);
      if (integer != null) {
        return new Resolved(INT, integer.longValue());
      }
      BigInteger unsigned = parseUint(plain, 0);
      if (unsigned != null) {
        return new Resolved(INT, unsigned);
      }
      if (YAML_STYLE_FLOAT.matcher(plain).matches()) {
        Double value = finiteDouble(plain);
        if (value != null) {
          return new Resolved(FLOAT, value);
        }
      }
      Resolved prefixed = prefixed(plain, "0b", 2);
      if (prefixed == null) {
        prefixed = prefixed(plain, "0o", 8);
      }
      if (prefixed != null) {
        return prefixed;
      }
    }
    return new Resolved(STR, in);
  }

  /**
   * A decimal float, or null where Go's {@code ParseFloat} fails: out of range. The callers match
   * the syntax first, so a malformed number is not expected here.
   */
  private static Double finiteDouble(String s) {
    try {
      double value = Double.parseDouble(s);
      return Double.isInfinite(value) ? null : value;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** go-yaml's explicit {@code 0b}/{@code 0o} fallbacks, which parse the rest with that base. */
  private static Resolved prefixed(String plain, String prefix, int base) {
    if (plain.startsWith(prefix)) {
      BigInteger integer = parseInt(plain.substring(2), base);
      if (integer != null) {
        return new Resolved(INT, integer.longValue());
      }
      BigInteger unsigned = parseUint(plain.substring(2), base);
      return unsigned == null ? null : new Resolved(INT, unsigned);
    }
    if (plain.startsWith("-" + prefix)) {
      BigInteger integer = parseInt("-" + plain.substring(3), base);
      return integer == null ? null : new Resolved(INT, integer.longValue());
    }
    return null;
  }

  /**
   * Go's {@code strconv.underscoreOK} for a number without a base prefix: an underscore must sit
   * between two digits.
   */
  private static boolean underscoreOk(String s) {
    char saw = '^';
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c >= '0' && c <= '9') {
        saw = '0';
      } else if (c == '_') {
        if (saw != '0') {
          return false;
        }
        saw = '_';
      } else if (saw == '_') {
        return false;
      } else {
        saw = '!';
      }
    }
    return saw != '_';
  }

  /** go-yaml's {@code resolveTable}. */
  private static char hint(char first) {
    if (first == '+' || first == '-') {
      return 'S';
    }
    if (first >= '0' && first <= '9') {
      return 'D';
    }
    if ("yYnNtTfFoO~<".indexOf(first) >= 0) {
      return 'M';
    }
    return first == '.' ? '.' : 0;
  }

  private static final BigInteger INT64_MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger INT64_MAX = BigInteger.valueOf(Long.MAX_VALUE);
  private static final BigInteger UINT64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

  /** Go's {@code strconv.ParseInt(s, base, 64)}, or null where it returns an error. */
  private static BigInteger parseInt(String s, int base) {
    if (s.isEmpty()) {
      return null;
    }
    boolean negative = s.charAt(0) == '-';
    String digits = s.charAt(0) == '+' || negative ? s.substring(1) : s;
    BigInteger magnitude = parseUint(digits, base);
    if (magnitude == null) {
      return null;
    }
    BigInteger value = negative ? magnitude.negate() : magnitude;
    return value.compareTo(INT64_MIN) < 0 || value.compareTo(INT64_MAX) > 0 ? null : value;
  }

  /**
   * Go's {@code strconv.ParseUint(s, base, 64)}, or null where it returns an error. Base 0 reads a
   * {@code 0b}, {@code 0o} or {@code 0x} prefix, or a leading {@code 0} as octal. Underscores are
   * never present: go-yaml strips them before parsing.
   */
  private static BigInteger parseUint(String s, int base) {
    if (s.isEmpty()) {
      return null;
    }
    String digits = s;
    int radix = base;
    if (base == 0) {
      radix = 10;
      if (s.charAt(0) == '0') {
        char marker = s.length() >= 3 ? Character.toLowerCase(s.charAt(1)) : 0;
        if (marker == 'b' || marker == 'o' || marker == 'x') {
          radix = marker == 'b' ? 2 : marker == 'o' ? 8 : 16;
          digits = s.substring(2);
        } else {
          radix = 8;
          digits = s.substring(1);
        }
      }
    }
    BigInteger value = BigInteger.ZERO;
    BigInteger bigRadix = BigInteger.valueOf(radix);
    for (int i = 0; i < digits.length(); i++) {
      int digit = Character.digit(digits.charAt(i), radix);
      if (digit < 0 || digits.charAt(i) > 'z') {
        return null;
      }
      value = value.multiply(bigRadix).add(BigInteger.valueOf(digit));
      if (value.compareTo(UINT64_MAX) > 0) {
        return null;
      }
    }
    // A bare "0" reads as octal with no digits, which Go accepts as zero.
    return value;
  }

  // ---------------------------------------------------------------------------------------------
  // To JSON, as OPA's jsonable and encoding/json do
  // ---------------------------------------------------------------------------------------------

  /** OPA's {@code jsonable}, plus the number formatting the JSON round trip applies. */
  private static Object jsonable(Object x) {
    if (x instanceof Map) {
      Map<String, Object> out = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : ((Map<?, ?>) x).entrySet()) {
        String key = keyString(entry.getKey());
        if (key == null) {
          throw new YamlError("unsupported map key: " + entry.getKey());
        }
        out.put(key, jsonable(entry.getValue()));
      }
      return out;
    }
    if (x instanceof List) {
      List<Object> out = new ArrayList<>(((List<?>) x).size());
      for (Object item : (List<?>) x) {
        out.add(jsonable(item));
      }
      return out;
    }
    if (x instanceof Long || x instanceof BigInteger) {
      return new SignatureHasher.NumberLiteral(x.toString());
    }
    if (x instanceof Double) {
      return new SignatureHasher.NumberLiteral(SignatureHasher.formatDoubleAsGo((Double) x));
    }
    return x;
  }

  /** OPA's {@code keyString}: the JSON object key a decoded mapping key becomes, or null if none. */
  private static String keyString(Object key) {
    if (key instanceof String) {
      return (String) key;
    }
    if (key instanceof Long || key instanceof BigInteger) {
      return key.toString();
    }
    if (key instanceof Boolean) {
      return key.toString();
    }
    if (key instanceof Double) {
      String formatted = formatFloat32(((Double) key).floatValue());
      switch (formatted) {
        case "+Inf":
          return ".inf";
        case "-Inf":
          return "-.inf";
        case "NaN":
          return ".nan";
        default:
          return formatted;
      }
    }
    return null;
  }

  /** Go's {@code strconv.FormatFloat(f, 'g', -1, 32)}. */
  // Package-private for tests.
  static String formatFloat32(float value) {
    if (Float.isNaN(value)) {
      return "NaN";
    }
    if (Float.isInfinite(value)) {
      return value > 0 ? "+Inf" : "-Inf";
    }
    if (value == 0) {
      return 1 / value < 0 ? "-0" : "0";
    }
    BigDecimal shortest = shortestRoundTrip(Math.abs(value));
    String digits = shortest.unscaledValue().toString();
    int pointPosition = digits.length() - shortest.scale();
    int exponent = pointPosition - 1;
    String sign = value < 0 ? "-" : "";
    // %e when the exponent is below -4 or at least 6, Go's precision for the shortest form.
    if (exponent < -4 || exponent >= 6) {
      String mantissa = digits.length() == 1 ? digits : digits.charAt(0) + "." + digits.substring(1);
      int magnitude = Math.abs(exponent);
      return sign + mantissa + "e" + (exponent < 0 ? "-" : "+") + (magnitude < 10 ? "0" : "") + magnitude;
    }
    return sign + SignatureHasher.fixedPoint(digits, pointPosition);
  }

  /** The shortest decimal that reads back as {@code value} in single precision. */
  // The exact binary value is the point: the search rounds it, not a decimal approximation of it.
  @SuppressWarnings("PMD.AvoidDecimalLiteralsInBigDecimalConstructor")
  private static BigDecimal shortestRoundTrip(float value) {
    BigDecimal exact = new BigDecimal(value);
    for (int precision = 1; precision < 9; precision++) {
      BigDecimal candidate = exact.round(new MathContext(precision, RoundingMode.HALF_EVEN));
      if (candidate.floatValue() == value) {
        return candidate.stripTrailingZeros();
      }
    }
    return exact.round(new MathContext(9, RoundingMode.HALF_EVEN)).stripTrailingZeros();
  }

  /** go-yaml's {@code failf}: the document cannot be read. */
  private static final class YamlError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    YamlError(String message) {
      super(message);
    }
  }
}
