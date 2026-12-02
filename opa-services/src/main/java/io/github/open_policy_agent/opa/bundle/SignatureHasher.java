package io.github.open_policy_agent.opa.bundle;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;

/**
 * Computes the per-file digests that a bundle's {@code .signatures.json} attests to.
 *
 * <p>Mirrors OPA's {@code bundle.SignatureHasher} (see {@code v1/bundle/hash.go}). Two hashing
 * modes exist, selected by filename via {@link #isStructuredDoc(String)}:
 *
 * <ul>
 *   <li><strong>Unstructured</strong> (Rego, {@code plan.json}, WASM, anything else): the raw file
 *       bytes are hashed as-is.
 *   <li><strong>Structured</strong> ({@code data.json}, {@code data.yaml}, {@code data.yml}, {@code .manifest}): the
 *       file is parsed and hashed over a canonical serialization — object keys sorted, no
 *       whitespace — so the digest is independent of formatting.
 * </ul>
 *
 * <p>The canonical form is <em>not</em> a JSON document: objects emit {@code {}, arrays {@code []},
 * and members are separated by {@code ,} with {@code :} between key and value, but the bytes are
 * fed straight to the digest rather than materialized.
 *
 * <h2>Number handling</h2>
 *
 * <p>Number parity with Go is subtle and matters, because a digest mismatch rejects an otherwise
 * valid bundle. Go decodes JSON with {@code json.Decoder.UseNumber()}, so a JSON number is hashed
 * as its <em>literal source text</em> — {@code 1.50} hashes as {@code 1.50}, not {@code 1.5}, and a
 * 20-digit integer keeps full precision. YAML takes a different path in Go ({@code YAMLToJSON}
 * re-encodes through Go's native types first), so YAML numbers are hashed in Go's canonical
 * {@code encoding/json} form: {@code 1.50} becomes {@code 1.5} and {@code 0x10} becomes {@code 16}.
 * This class reproduces both paths.
 */
final class SignatureHasher {

  /** Base name of the bundle signatures file, which may sit anywhere in the bundle. */
  static final String SIGNATURES_FILE = ".signatures.json";

  /**
   * Jackson's default {@link StreamReadConstraints} cap string values at 20 MB, names at 50 000
   * characters, and numbers at 1 000 digits. Go's {@code json.Decoder} has no such caps, so leaving
   * them in place would reject a bundle {@code opa sign} produced happily — a false "digest could
   * not be computed" on legitimate input. The document is already fully buffered and bounded by the
   * bundle's {@code max_size_bytes}, so relaxing these does not widen the memory exposure. Nesting is
   * left to {@link #MAX_DEPTH}, which is stricter and reports a clearer error.
   */
  private static final StreamReadConstraints RELAXED_CONSTRAINTS =
      StreamReadConstraints.builder()
          .maxStringLength(Integer.MAX_VALUE)
          .maxNameLength(Integer.MAX_VALUE)
          .maxNumberLength(Integer.MAX_VALUE)
          .build();

  private static final JsonFactory JSON_FACTORY =
      JsonFactory.builder().streamReadConstraints(RELAXED_CONSTRAINTS).build();


  /**
   * Maximum nesting depth accepted while parsing a structured document. The canonical walk is
   * recursive, so an attacker-supplied bundle with pathological nesting could otherwise exhaust the
   * stack before any signature is checked.
   */
  static final int MAX_DEPTH = 500;

  private SignatureHasher() {}

  /**
   * Whether a bundle file is hashed as parsed structure rather than as raw bytes.
   *
   * <p>Matches OPA's {@code IsStructuredDoc} (v1.22.0+): the decision is made on the <em>base
   * name</em>, so {@code roles/data.json} is structured too. {@code .manifest.pb} is hashed as raw
   * protobuf wire bytes, and any other file, including one named {@code signatures.json}, as raw
   * bytes.
   */
  static boolean isStructuredDoc(String path) {
    String base = baseName(path);
    return base.equals("data.json")
        || base.equals("data.yaml")
        || base.equals("data.yml")
        || base.equals(BundleFormat.MANIFEST_JSON);
  }

  /**
   * Whether a bundle file is the signatures file. As in OPA's {@code IsSignaturesFile} (v1.22.0+),
   * it is matched by its exact base name, so it is found under any directory prefix.
   */
  static boolean isSignaturesFile(String path) {
    return baseName(path).equals(SIGNATURES_FILE);
  }

  /** The error for a second signatures file, as OPA reports it. */
  static BundleVerificationException multipleSignaturesFiles(String first, String second) {
    return new BundleVerificationException(
        "bundle contains multiple signatures files: \"" + first + "\" and \"" + second + "\"");
  }

  private static String baseName(String path) {
    int slash = path.lastIndexOf('/');
    return slash < 0 ? path : path.substring(slash + 1);
  }

  /**
   * Compute the signature digest of a bundle file.
   *
   * @param path the file's bundle-relative path, used only to pick the hashing mode
   * @param content the file's raw bytes
   * @param algorithm the hashing algorithm named in the signature entry (e.g. {@code SHA-256})
   * @return the raw digest bytes
   * @throws BundleVerificationException if the algorithm is unsupported or a structured document
   *     cannot be parsed
   */
  static byte[] hash(String path, byte[] content, String algorithm) {
    MessageDigest digest = newDigest(algorithm);
    if (isStructuredDoc(path)) {
      Object parsed;
      try {
        parsed = parseStructured(content);
      } catch (IOException | JacksonException e) {
        throw new BundleVerificationException(
            "failed to parse structured file " + path + " for digest computation: " + e.getMessage(),
            e);
      }
      walk(parsed, digest, 0);
    } else {
      digest.update(content);
    }
    return digest.digest();
  }

  /**
   * Map an OPA hashing-algorithm name to a JDK {@link MessageDigest}. OPA's names line up with the
   * JDK's apart from the truncated SHA-512 variants, which the JDK spells with a slash.
   */
  private static MessageDigest newDigest(String algorithm) {
    String jdkName;
    // Go's NewSignatureHasher matches the names exactly.
    switch (algorithm == null ? "" : algorithm) {
      case "MD5":
        jdkName = "MD5";
        break;
      case "SHA-1":
        jdkName = "SHA-1";
        break;
      case "SHA-224":
        jdkName = "SHA-224";
        break;
      case "SHA-256":
        jdkName = "SHA-256";
        break;
      case "SHA-384":
        jdkName = "SHA-384";
        break;
      case "SHA-512":
        jdkName = "SHA-512";
        break;
      case "SHA-512-224":
        jdkName = "SHA-512/224";
        break;
      case "SHA-512-256":
        jdkName = "SHA-512/256";
        break;
      default:
        throw new BundleVerificationException("unsupported hashing algorithm: " + algorithm);
    }
    try {
      return MessageDigest.getInstance(jdkName);
    } catch (NoSuchAlgorithmException e) {
      throw new BundleVerificationException(
          "hashing algorithm " + algorithm + " is not available in this JVM", e);
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Parsing
  // ---------------------------------------------------------------------------------------------

  /**
   * Parse a structured document into the tree the canonical walk consumes.
   *
   * <p>Follows Go's {@code util.Unmarshal}: strip a UTF-8 BOM, try JSON, and fall back to YAML.
   * Because YAML is a superset of JSON, a well-formed JSON file always takes the JSON branch — which
   * matters, since only that branch preserves number literals. The YAML branch is {@link GoYaml},
   * which reads the document as go-yaml does.
   */
  private static Object parseStructured(byte[] content) throws IOException {
    byte[] bytes = stripBom(content);
    try (JsonParser parser = JSON_FACTORY.createParser(ObjectReadContext.empty(), bytes)) {
      return parseTree(parser);
    } catch (IOException | JacksonException jsonFailure) {
      // Jackson 3 reports malformed input with the unchecked JacksonException.
      if (needsGoText(bytes)) {
        // Go's json.Valid also accepts invalid UTF-8 inside strings and a lone surrogate escape in
        // a property name, which its decoder reads as U+FFFD and Jackson rejects. Retry with the
        // text Go would read; only documents that need it pay for the copy.
        try (JsonParser parser =
            JSON_FACTORY.createParser(ObjectReadContext.empty(), replaceLoneSurrogateEscapes(goString(bytes)))) {
          return parseTree(parser);
        } catch (IOException | JacksonException retryFailure) {
          jsonFailure.addSuppressed(retryFailure);
        }
      }
      try {
        return GoYaml.read(bytes);
      } catch (IOException yamlFailure) {
        // The JSON error is the more useful of the two for the common case of a malformed
        // data.json, so report that one and keep the YAML attempt as suppressed context.
        jsonFailure.addSuppressed(yamlFailure);
        throw jsonFailure;
      }
    }
  }

  /**
   * Whether {@code bytes} hold invalid UTF-8 or what may be a surrogate escape ({@code \\uD800}
   * to {@code \\uDFFF}): the cases Go reads as JSON and Jackson does not.
   */
  private static boolean needsGoText(byte[] bytes) {
    int i = 0;
    while (i < bytes.length) {
      int b = bytes[i] & 0xFF;
      if (b >= 0x80) {
        int length = utf8SequenceLength(bytes, i);
        if (length < 0) {
          return true;
        }
        i += length;
        continue;
      }
      if (b == '\\' && i + 3 < bytes.length && bytes[i + 1] == 'u'
          && (bytes[i + 2] == 'd' || bytes[i + 2] == 'D')
          && Character.digit(bytes[i + 3], 16) >= 8) {
        return true;
      }
      i++;
    }
    return false;
  }

  /**
   * Bytes as Go reads them into a string: each byte that does not start a valid UTF-8 sequence
   * becomes U+FFFD, as {@code encoding/json} decodes invalid UTF-8.
   */
  static String goString(byte[] bytes) {
    StringBuilder out = new StringBuilder(bytes.length);
    int i = 0;
    while (i < bytes.length) {
      int b = bytes[i] & 0xFF;
      if (b < 0x80) {
        out.append((char) b);
        i++;
        continue;
      }
      int length = utf8SequenceLength(bytes, i);
      if (length < 0) {
        out.append('\uFFFD');
        i++;
      } else {
        out.append(new String(bytes, i, length, StandardCharsets.UTF_8));
        i += length;
      }
    }
    return out.toString();
  }

  /**
   * The length of the valid UTF-8 sequence that starts with the non-ASCII byte at {@code i}, or -1
   * if there is none, by Go's rules: no overlong forms, surrogates, or code points past U+10FFFF.
   */
  private static int utf8SequenceLength(byte[] bytes, int i) {
    int b = bytes[i] & 0xFF;
    int length;
    int min;
    int cp;
    if (b >= 0xC2 && b <= 0xDF) {
      length = 2;
      min = 0x80;
      cp = b & 0x1F;
    } else if (b >= 0xE0 && b <= 0xEF) {
      length = 3;
      min = 0x800;
      cp = b & 0x0F;
    } else if (b >= 0xF0 && b <= 0xF4) {
      length = 4;
      min = 0x10000;
      cp = b & 0x07;
    } else {
      return -1;
    }
    if (i + length > bytes.length) {
      return -1;
    }
    for (int j = 1; j < length; j++) {
      int c = bytes[i + j] & 0xFF;
      if ((c & 0xC0) != 0x80) {
        return -1;
      }
      cp = (cp << 6) | (c & 0x3F);
    }
    return cp >= min && cp <= 0x10FFFF && (cp < 0xD800 || cp > 0xDFFF) ? length : -1;
  }

  /**
   * {@code s} with each unpaired surrogate replaced by U+FFFD, as Go's {@code encoding/json} reads
   * a lone {@code \\uD800} escape. Jackson keeps the lone {@code char} in a value.
   */
  static String withoutLoneSurrogates(String s) {
    StringBuilder out = null;
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
        if (out != null) {
          out.append(c).append(s.charAt(i + 1));
        }
        i += 2;
        continue;
      }
      if (Character.isSurrogate(c)) {
        if (out == null) {
          out = new StringBuilder(s.length()).append(s, 0, i);
        }
        out.append('\uFFFD');
      } else if (out != null) {
        out.append(c);
      }
      i++;
    }
    return out == null ? s : out.toString();
  }

  /**
   * {@code json} with each {@code \\u} escape of an unpaired surrogate replaced by {@code \\uFFFD},
   * which is how Go's {@code encoding/json} decodes one: a surrogate escape stands only when a high
   * one is directly followed by a low one. Jackson keeps a lone surrogate in a value, which UTF-8
   * cannot encode, and rejects one in a property name. Only text inside strings can hold a
   * backslash in valid JSON, so the scan needs no string tracking.
   */
  static String replaceLoneSurrogateEscapes(String json) {
    StringBuilder out = null;
    int copied = 0;
    int i = 0;
    while (i < json.length()) {
      if (json.charAt(i) != '\\' || i + 1 >= json.length()) {
        i++;
        continue;
      }
      int unit = json.charAt(i + 1) == 'u' ? hex4(json, i + 2) : -1;
      if (unit < 0 || !Character.isSurrogate((char) unit)) {
        i += unit < 0 ? 2 : 6;
        continue;
      }
      int next = json.startsWith("\\u", i + 6) ? hex4(json, i + 8) : -1;
      if (Character.isHighSurrogate((char) unit) && next >= 0 && Character.isLowSurrogate((char) next)) {
        i += 12;
        continue;
      }
      if (out == null) {
        out = new StringBuilder(json.length());
      }
      out.append(json, copied, i).append("\\uFFFD");
      i += 6;
      copied = i;
    }
    return out == null ? json : out.append(json, copied, json.length()).toString();
  }

  /** The value of the four hex digits at {@code start}, or -1 if there are not four. */
  private static int hex4(String s, int start) {
    if (start + 4 > s.length()) {
      return -1;
    }
    int value = 0;
    for (int i = start; i < start + 4; i++) {
      int digit = Character.digit(s.charAt(i), 16);
      if (digit < 0 || s.charAt(i) > 'f') {
        return -1;
      }
      value = (value << 4) | digit;
    }
    return value;
  }

  /** Strip a leading UTF-8 BOM, as Go's {@code util.Unmarshal} does (RFC 8259 section 8.1). */
  private static byte[] stripBom(byte[] content) {
    if (content.length > 2
        && (content[0] & 0xFF) == 0xEF
        && (content[1] & 0xFF) == 0xBB
        && (content[2] & 0xFF) == 0xBF) {
      byte[] stripped = new byte[content.length - 3];
      System.arraycopy(content, 3, stripped, 0, stripped.length);
      return stripped;
    }
    return content;
  }

  /**
   * Read one complete JSON document, rejecting trailing content so that a JSON parse of a YAML
   * multi-document (or of a JSON value followed by junk) fails and falls through to the YAML branch,
   * as Go's {@code json.Valid} check does. Numbers hash as their literal source text, as Go's
   * {@code json.Number} does.
   */
  private static Object parseTree(JsonParser parser) throws IOException {
    if (parser.nextToken() == null) {
      throw new IOException("empty document");
    }
    Object value = parseValue(parser, 0);
    if (parser.nextToken() != null) {
      throw new IOException("trailing content after JSON value");
    }
    return value;
  }

  private static Object parseValue(JsonParser parser, int depth)
      throws IOException {
    if (depth > MAX_DEPTH) {
      throw new IOException("document nesting exceeds " + MAX_DEPTH + " levels");
    }
    JsonToken token = parser.currentToken();
    if (token == null) {
      throw new IOException("unexpected end of document");
    }
    switch (token) {
      case START_OBJECT:
        // LinkedHashMap keeps insertion order for stable error reporting; the canonical walk sorts
        // keys itself. A repeated key overwrites, matching Go's last-one-wins decoding.
        Map<String, Object> object = new LinkedHashMap<>();
        while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
          String field = withoutLoneSurrogates(parser.currentName());
          parser.nextToken();
          object.put(field, parseValue(parser, depth + 1));
        }
        return object;
      case START_ARRAY:
        List<Object> array = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
          array.add(parseValue(parser, depth + 1));
        }
        return array;
      case VALUE_STRING:
        return withoutLoneSurrogates(parser.getString());
      case VALUE_NUMBER_INT:
      case VALUE_NUMBER_FLOAT:
        return new NumberLiteral(parser.getString());
      case VALUE_TRUE:
        return Boolean.TRUE;
      case VALUE_FALSE:
        return Boolean.FALSE;
      case VALUE_NULL:
        return null;
      default:
        throw new IOException("unexpected token " + token);
    }
  }

  /**
   * Format a double exactly as Go's {@code encoding/json} does.
   *
   * <p>Go picks fixed-point notation for magnitudes in {@code [1e-6, 1e21)} and exponent notation
   * outside it, emitting the shortest digit string that round-trips (see {@link
   * #shortestRoundTrip}), and — unlike {@code strconv} on its own — trims the zero padding from
   * negative exponents ({@code 1e-07} becomes {@code 1e-7}).
   */
  // Package-private for the differential test against Go's encoding/json output.
  static String formatDoubleAsGo(double value) {
    if (Double.isNaN(value) || Double.isInfinite(value)) {
      // Go's json.Marshal rejects these outright, so a bundle containing one could never have been
      // signed by OPA in the first place.
      throw new BundleVerificationException(
          "cannot hash non-finite number " + value + " (unsupported by OPA's signature format)");
    }
    if (value == 0.0) {
      // Covers -0.0, which Go prints as "-0".
      return (1 / value < 0) ? "-0" : "0";
    }

    BigDecimal shortest = shortestRoundTrip(Math.abs(value));
    String digits = shortest.unscaledValue().toString();
    // A BigDecimal is unscaled * 10^-scale, so value == 0.<digits> * 10^(len(digits) - scale).
    int exponent = digits.length() - shortest.scale();

    String sign = value < 0 ? "-" : "";
    double abs = Math.abs(value);
    if (abs >= 1e-6 && abs < 1e21) {
      return sign + fixedPoint(digits, exponent);
    }
    // Exponent notation: d[.ddd]e±XX, where Go pads positive exponents to two digits (they are
    // always >= 21 here anyway) and leaves negative ones unpadded.
    StringBuilder out = new StringBuilder(sign);
    out.append(digits.charAt(0));
    if (digits.length() > 1) {
      out.append('.').append(digits, 1, digits.length());
    }
    int sciExponent = exponent - 1;
    out.append('e').append(sciExponent < 0 ? '-' : '+');
    int magnitude = Math.abs(sciExponent);
    if (sciExponent >= 0 && magnitude < 10) {
      out.append('0');
    }
    out.append(magnitude);
    return out.toString();
  }

  /**
   * Find the shortest decimal that round-trips to {@code value}, with trailing zeros stripped.
   *
   * <p>Go's {@code strconv.AppendFloat(..., 'g', -1, 64)} emits the fewest digits that parse back to
   * the same {@code float64}. {@link Double#toString} is <em>not</em> a substitute: through JDK 18 it
   * guarantees only enough digits to distinguish adjacent doubles, not the fewest (JDK-4511638, fixed
   * in JDK 19), so it renders {@code 1e23} as {@code 9.999999999999999E22}. This project targets JDK
   * 17, and the digit string feeds a signature digest, so the search is done explicitly.
   */
  // new BigDecimal(double) is deliberate and must not become BigDecimal.valueOf: we need the double's
  // exact binary value to search outward from. valueOf routes through Double.toString, which is the
  // very approximation this method exists to avoid.
  @SuppressWarnings("PMD.AvoidDecimalLiteralsInBigDecimalConstructor")
  private static BigDecimal shortestRoundTrip(double value) {
    BigDecimal exact = new BigDecimal(value);
    for (int precision = 1; precision < 17; precision++) {
      BigDecimal candidate = exact.round(context(precision));
      if (candidate.doubleValue() == value) {
        return candidate.stripTrailingZeros();
      }
    }
    // 17 significant digits always round-trip for a finite double.
    return exact.round(context(17)).stripTrailingZeros();
  }

  /**
   * Rounding context for the digit search. {@link RoundingMode#HALF_EVEN} is required rather than
   * {@link MathContext}'s default {@code HALF_UP}: when the truncated remainder is exactly half, both
   * neighbours round-trip, and Go's shortest-representation algorithm resolves that tie to the even
   * digit. {@code HALF_UP} would render the double {@code 2187956796191294.25} as
   * {@code 2187956796191294.3} where Go emits {@code .2}.
   */
  private static MathContext context(int precision) {
    return new MathContext(precision, RoundingMode.HALF_EVEN);
  }

  /** Render {@code 0.<digits> * 10^exponent} in plain fixed-point notation, without a sign. */
  static String fixedPoint(String digits, int exponent) {
    if (exponent <= 0) {
      return "0." + "0".repeat(-exponent) + digits;
    }
    if (exponent >= digits.length()) {
      return digits + "0".repeat(exponent - digits.length());
    }
    return digits.substring(0, exponent) + "." + digits.substring(exponent);
  }

  // ---------------------------------------------------------------------------------------------
  // Canonical walk
  // ---------------------------------------------------------------------------------------------

  /**
   * Feed the canonical serialization of {@code value} to {@code digest}.
   *
   * <p>Object keys are ordered by their UTF-8 byte sequence, matching Go's string ordering. Java's
   * natural {@link String} ordering compares UTF-16 code units instead, which disagrees for
   * supplementary-plane keys, so the comparison is done on encoded bytes.
   */
  private static void walk(Object value, MessageDigest digest, int depth) {
    if (depth > MAX_DEPTH) {
      throw new BundleVerificationException("document nesting exceeds " + MAX_DEPTH + " levels");
    }
    if (value instanceof Map) {
      @SuppressWarnings("unchecked")
      Map<String, Object> object = (Map<String, Object>) value;
      digest.update((byte) '{');
      // Encode each key once; Go sorts them by their UTF-8 bytes.
      List<Map.Entry<byte[], String>> keys = new ArrayList<>(object.size());
      for (String key : object.keySet()) {
        keys.add(Map.entry(utf8(key), key));
      }
      keys.sort((a, b) -> compareBytes(a.getKey(), b.getKey()));
      boolean first = true;
      for (Map.Entry<byte[], String> sorted : keys) {
        String key = sorted.getValue();
        if (!first) {
          digest.update((byte) ',');
        }
        first = false;
        digest.update(encodeString(key));
        digest.update((byte) ':');
        walk(object.get(key), digest, depth + 1);
      }
      digest.update((byte) '}');
    } else if (value instanceof List) {
      digest.update((byte) '[');
      boolean first = true;
      for (Object element : (List<?>) value) {
        if (!first) {
          digest.update((byte) ',');
        }
        first = false;
        walk(element, digest, depth + 1);
      }
      digest.update((byte) ']');
    } else if (value instanceof NumberLiteral) {
      digest.update(((NumberLiteral) value).text.getBytes(StandardCharsets.UTF_8));
    } else if (value instanceof String) {
      digest.update(encodeString((String) value));
    } else if (value == null) {
      digest.update("null".getBytes(StandardCharsets.UTF_8));
    } else if (value instanceof Boolean) {
      digest.update((((Boolean) value) ? "true" : "false").getBytes(StandardCharsets.UTF_8));
    } else {
      throw new BundleVerificationException(
          "cannot hash value of type " + value.getClass().getName());
    }
  }

  /**
   * {@code s} as UTF-8, refusing an unpaired surrogate, which {@link String#getBytes} would write as
   * {@code ?} and so collide with a real {@code ?}. Only YAML can produce one by now (a {@code
   * "\\uD800"} escape), and Go fails to read such a document.
   */
  private static byte[] utf8(String s) {
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
        i += 2;
        continue;
      }
      if (Character.isSurrogate(c)) {
        throw new BundleVerificationException(
            "cannot hash a string with an unpaired surrogate (U+" + Integer.toHexString(c).toUpperCase(Locale.ROOT) + ")");
      }
      i++;
    }
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static int compareBytes(byte[] a, byte[] b) {
    int len = Math.min(a.length, b.length);
    for (int i = 0; i < len; i++) {
      int diff = (a[i] & 0xFF) - (b[i] & 0xFF);
      if (diff != 0) {
        return diff;
      }
    }
    return a.length - b.length;
  }

  /**
   * U+2028 and U+2029 as escaped literals: both are line terminators to the Java lexer, so they
   * cannot appear verbatim in a char literal.
   */
  private static final char LINE_SEPARATOR = '\u2028';

  private static final char PARAGRAPH_SEPARATOR = '\u2029';

  /**
   * Encode a string as Go's {@code json.Encoder} with {@code SetEscapeHTML(false)} would.
   *
   * <p>That means {@code <}, {@code >} and {@code &} are left alone (unlike Go's default encoder),
   * control characters use the short escapes where they exist and {@code \\uXXXX} otherwise, and
   * U+2028 / U+2029 are always escaped — they are valid JSON but break JavaScript parsers, so Go
   * escapes them regardless of the HTML setting.
   */
  private static byte[] encodeString(String value) {
    StringBuilder out = new StringBuilder(value.length() + 2);
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"':
          out.append("\\\"");
          break;
        case '\\':
          out.append("\\\\");
          break;
        case '\b':
          out.append("\\b");
          break;
        case '\f':
          out.append("\\f");
          break;
        case '\n':
          out.append("\\n");
          break;
        case '\r':
          out.append("\\r");
          break;
        case '\t':
          out.append("\\t");
          break;
        case LINE_SEPARATOR:
          out.append("\\u2028");
          break;
        case PARAGRAPH_SEPARATOR:
          out.append("\\u2029");
          break;
        default:
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
          break;
      }
    }
    out.append('"');
    return utf8(out.toString());
  }

  /**
   * A number carried as the exact text to hash, so that the canonical walk never round-trips it
   * through a Java numeric type and loses the distinction between e.g. {@code 1.50} and {@code 1.5}.
   */
  static final class NumberLiteral {
    private final String text;

    NumberLiteral(String text) {
      this.text = text;
    }

    @Override
    public String toString() {
      return text;
    }
  }

  /** Render raw digest bytes as lowercase hex, the encoding used in {@code .signatures.json}. */
  static String toHex(byte[] bytes) {
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
    }
    return sb.toString();
  }

  /** Decode a lowercase- or uppercase-hex digest from a signature entry. */
  /** An ASCII hex digit's value, or -1: Go's {@code hex.DecodeString} accepts no other digits. */
  private static int hexDigit(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
    }
    return c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
  }

  static byte[] fromHex(String hex) {
    if (hex == null || hex.length() % 2 != 0) {
      throw new BundleVerificationException("malformed hex digest in bundle signature: " + hex);
    }
    byte[] out = new byte[hex.length() / 2];
    for (int i = 0; i < out.length; i++) {
      int hi = hexDigit(hex.charAt(i * 2));
      int lo = hexDigit(hex.charAt(i * 2 + 1));
      if (hi < 0 || lo < 0) {
        throw new BundleVerificationException("malformed hex digest in bundle signature: " + hex);
      }
      out[i] = (byte) ((hi << 4) | lo);
    }
    return out;
  }
}
