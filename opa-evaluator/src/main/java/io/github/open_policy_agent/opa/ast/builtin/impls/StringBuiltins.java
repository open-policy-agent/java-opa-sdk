package io.github.open_policy_agent.opa.ast.builtin.impls;

import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.assertArgType;
import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.getArg;
import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.getInt64Arg;
import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.getIntArg;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaDynamic;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.ast.builtin.impls.utils.SprintfUtil;
import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoCollection;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;

public class StringBuiltins {

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    StringBuiltins instance = new StringBuiltins();
    return Map.ofEntries(
            Map.entry("contains", instance::contains),
            Map.entry("indexof", instance::indexOf),
            Map.entry("trim", instance::trim),
            Map.entry("trim_left", instance::trimLeft),
            Map.entry("trim_right", instance::trimRight),
            Map.entry("upper", instance::upper),
            Map.entry("substring", instance::substring),
            Map.entry("lower", instance::lower),
            Map.entry("concat", instance::concat),
            Map.entry("sprintf", instance::sprintf),
            Map.entry("split", instance::split),
            Map.entry("strings.split_n", instance::splitN),
            Map.entry("replace", instance::replace),
            Map.entry("startswith", instance::startsWith),
            Map.entry("endswith", instance::endsWith),
            Map.entry("format_int", instance::formatInt),
            Map.entry("strings.reverse", instance::reverse),
            Map.entry("strings.count", instance::count),
            Map.entry("indexof_n", instance::indexOfN),
            Map.entry("strings.any_suffix_match", instance::anySuffixMatch),
            Map.entry("strings.any_prefix_match", instance::anyPrefixMatch),
            Map.entry("strings.replace_n", instance::replaceN),
            Map.entry("trim_prefix", instance::trimPrefix),
            Map.entry("trim_space", instance::trimSpace),
            Map.entry("trim_suffix", instance::trimSuffix));
  }

  @OpaBuiltin(
      name = "trim_space",
      description = "Returns `value` with all leading or trailing spaces removed.",
      categories = {"strings"},
      args = {@OpaType(type = "string", name = "value", description = "string to trim")},
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "string leading and trailing white space cut off"))
  public RegoString trimSpace(EvaluationContext ctx, RegoValue[] args) {
    String value = getArg(args, 0, RegoString.class).getValue();

    return new RegoString(value.trim());
  }

  @OpaBuiltin(
      name = "trim_suffix",
      description = "Returns `value` with all trailing occurrences of `prefix` removed.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "value", description = "string to trim"),
        @OpaType(type = "string", name = "suffix", description = "suffix to cut off")
      },
      result =
          @OpaType(type = "string", name = "output", description = "string with `suffix` cut off"))
  public RegoString trimSuffix(EvaluationContext ctx, RegoValue[] args) {
    String value = getArg(args, 0, RegoString.class).getValue();
    String prefix = getArg(args, 1, RegoString.class).getValue();

    String output = value;
    if (value.endsWith(prefix)) {
      output = value.substring(0, value.length() - prefix.length());
    }
    return new RegoString(output);
  }

  @OpaBuiltin(
      name = "trim_prefix",
      description = "Returns `value` with all leading occurrences of `prefix` removed.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "value", description = "string to trim"),
        @OpaType(type = "string", name = "prefix", description = "prefix to cut off")
      },
      result =
          @OpaType(type = "string", name = "output", description = "string with `prefix` cut off"))
  public RegoString trimPrefix(EvaluationContext ctx, RegoValue[] args) {
    String value = getArg(args, 0, RegoString.class).getValue();
    String prefix = getArg(args, 1, RegoString.class).getValue();

    String output = value;
    if (value.startsWith(prefix)) {
      output = value.substring(prefix.length());
    }
    return new RegoString(output);
  }

  @OpaBuiltin(
      name = "strings.replace_n",
      description = "Replace all occurrences of a pattern with a replacement",
      categories = {"strings"},
      args = {
        @OpaType(type = "object", name = "patterns", description = "replacement pairs"),
        @OpaType(
            type = "string",
            name = "value",
            description = "string to replace substring matches in")
      },
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "string with replaced substrings"))
  public RegoString replaceN(EvaluationContext ctx, RegoValue[] args) {
    RegoObject patterns = getArg(args, 0, RegoObject.class);
    String value = getArg(args, 1, RegoString.class).getValue();

    List<Map.Entry<RegoValue, RegoValue>> entries =
        new ArrayList<>(patterns.getProperties().entrySet());
    List<String[]> pairs = new ArrayList<>(entries.size());
    for (Map.Entry<RegoValue, RegoValue> entry : entries) {
      if (!(entry.getKey() instanceof RegoString)) {
        throw new TypeError("operand 1 non-string key found in pattern object");
      }
      if (!(entry.getValue() instanceof RegoString)) {
        throw new TypeError("operand 1 non-string value found in pattern object");
      }
      pairs.add(
          new String[] {
            ((RegoString) entry.getKey()).getValue(),
            ((RegoString) entry.getValue()).getValue()
          });
    }
    pairs.sort(Comparator.comparing(p -> p[0]));

    // Single left-to-right scan matching Go's strings.NewReplacer semantics:
    // at each position, try all patterns in order and take the first match. An empty key matches
    // at every position, including the end, but not twice in a row at the same position.
    StringBuilder sb = new StringBuilder(value.length());
    int i = 0;
    boolean prevMatchEmpty = false;
    while (i <= value.length()) {
      String[] match = null;
      for (String[] pair : pairs) {
        if (pair[0].isEmpty() && prevMatchEmpty) {
          continue;
        }
        if (value.startsWith(pair[0], i)) {
          match = pair;
          break;
        }
      }
      prevMatchEmpty = match != null && match[0].isEmpty();
      if (match != null) {
        sb.append(match[1]);
        i += match[0].length();
      } else if (i < value.length()) {
        int cp = value.codePointAt(i);
        sb.appendCodePoint(cp);
        i += Character.charCount(cp);
      } else {
        break;
      }
    }
    return new RegoString(sb.toString());
  }

  @OpaBuiltin(
      name = "contains",
      description = "Returns true if the search string is included in the base string",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "haystack", description = "string to search in"),
        @OpaType(type = "string", name = "needle", description = "substring to look for")
      },
      result =
          @OpaType(
              type = "boolean",
              name = "result",
              description = "result of the containment check"))
  public RegoValue contains(EvaluationContext ctx, RegoValue[] args) {
    String haystack = getArg(args, 0, RegoString.class).getValue();
    String needle = getArg(args, 1, RegoString.class).getValue();

    if (haystack.contains(needle)) {
      return RegoBoolean.TRUE;
    }
    return RegoBoolean.FALSE;
  }

  @OpaBuiltin(
      name = "indexof",
      description = "Returns the index of a substring contained inside a string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "haystack", description = "string to search in"),
        @OpaType(type = "string", name = "needle", description = "substring to look for")
      },
      result =
          @OpaType(
              type = "number",
              name = "output",
              description = "index of first occurrence, `-1` if not found"))
  public RegoValue indexOf(EvaluationContext ctx, RegoValue[] args) {
    String haystack = getArg(args, 0, RegoString.class).getValue();
    String needle = getArg(args, 1, RegoString.class).getValue();
    if (needle.isEmpty()) {
      throw new BuiltinError("empty search character");
    }

    int idx = haystack.indexOf(needle);
    return RegoInt32.of(idx < 0 ? idx : haystack.codePointCount(0, idx));
  }

  @OpaBuiltin(
      name = "trim",
      description =
          "Returns `value` with all leading or trailing instances of the `cutset` characters removed.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "value", description = "string to trim"),
        @OpaType(
            type = "string",
            name = "cutset",
            description = "string of characters that are cut off")
      },
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "string trimmed of `cutset` characters"))
  public RegoValue trim(EvaluationContext ctx, RegoValue[] args) {
    return new RegoString(
        trimCodePoints(
            getArg(args, 0, RegoString.class).getValue(),
            getArg(args, 1, RegoString.class).getValue(),
            true,
            true));
  }

  @OpaBuiltin(
      name = "trim_left",
      description =
          "Returns `value` with all leading instances of the `cutset` characters removed.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "value", description = "string to trim"),
        @OpaType(
            type = "string",
            name = "cutset",
            description = "string of characters that are cut off on the left")
      },
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "string left-trimmed of `cutset` characters"))
  public RegoString trimLeft(EvaluationContext ctx, RegoValue[] args) {
    return new RegoString(
        trimCodePoints(
            getArg(args, 0, RegoString.class).getValue(),
            getArg(args, 1, RegoString.class).getValue(),
            true,
            false));
  }

  @OpaBuiltin(
      name = "trim_right",
      description =
          "Returns `value` with all trailing instances of the `cutset` characters removed.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "value", description = "string to trim"),
        @OpaType(
            type = "string",
            name = "cutset",
            description = "string of characters that are cut off on the right")
      },
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "string right-trimmed of `cutset` characters"))
  public RegoString trimRight(EvaluationContext ctx, RegoValue[] args) {
    return new RegoString(
        trimCodePoints(
            getArg(args, 0, RegoString.class).getValue(),
            getArg(args, 1, RegoString.class).getValue(),
            false,
            true));
  }

  // Go maps one code point at a time (unicode.ToUpper/ToLower), not whole strings with the special
  // cases Java adds, such as "ß" to "SS".
  private static String mapCodePoints(String value, IntUnaryOperator mapping) {
    final int[] mapped = value.codePoints().map(mapping).toArray();
    return new String(mapped, 0, mapped.length);
  }

  // ASCII maps the same either way; other text keeps the per-code-point mapping.
  private static String mapCase(String value, boolean upper) {
    if (isAscii(value)) {
      return upper ? value.toUpperCase(Locale.ROOT) : value.toLowerCase(Locale.ROOT);
    }
    return mapCodePoints(value, upper ? Character::toUpperCase : Character::toLowerCase);
  }

  private static boolean isAscii(String value) {
    final int length = value.length();
    final char[] block = new char[Math.min(length, 512)];
    for (int from = 0; from < length; from += block.length) {
      final int count = Math.min(block.length, length - from);
      value.getChars(from, from + count, block, 0);
      int bits = 0;
      for (int i = 0; i < count; i++) {
        bits |= block[i];
      }
      if (bits >= 0x80) {
        return false;
      }
    }
    return true;
  }

  // The cutset is a set of code points, as in Go, so a surrogate pair is never split.
  private static String trimCodePoints(String value, String cutset, boolean left, boolean right) {
    final Set<Integer> cut = cutset.codePoints().boxed().collect(Collectors.toSet());
    int start = 0;
    int end = value.length();
    while (left && start < end && cut.contains(value.codePointAt(start))) {
      start += Character.charCount(value.codePointAt(start));
    }
    while (right && end > start && cut.contains(value.codePointBefore(end))) {
      end -= Character.charCount(value.codePointBefore(end));
    }
    return value.substring(start, end);
  }

  @OpaBuiltin(
      name = "upper",
      description = "Returns the input string but with all characters in upper-case.",
      categories = {"strings"},
      args = {
        @OpaType(
            type = "string",
            name = "x",
            description = "string that is converted to upper-case")
      },
      result = @OpaType(type = "string", name = "y", description = "upper-case of x"))
  public RegoValue upper(EvaluationContext ctx, RegoValue[] args) {
    String x = getArg(args, 0, RegoString.class).getValue();
    return new RegoString(mapCase(x, true));
  }

  @OpaBuiltin(
      name = "substring",
      description =
          "Returns the  portion of a string for a given `offset` and a `length`.  If `length < 0`, `output` is the remainder of the string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "value", description = "string to extract substring from"),
        @OpaType(type = "number", name = "offset", description = "offset, must be positive"),
        @OpaType(
            type = "number",
            name = "length",
            description = "length of the substring starting from `offset`")
      },
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "substring of `value` from `offset`, of length `length`"))
  public RegoValue substring(EvaluationContext ctx, RegoValue[] args) {
    String value = getArg(args, 0, RegoString.class).getValue();
    int offset = getIntArg(args, 1);
    int length = getIntArg(args, 2);

    if (offset < 0) {
      throw new BuiltinError("negative offset");
    }

    // offset and length count code points, not UTF-16 units
    final int codePoints = value.codePointCount(0, value.length());
    String ss;
    if (offset > codePoints) {
      ss = "";
    } else {
      final int start = value.offsetByCodePoints(0, offset);
      ss =
          length < 0 || length > codePoints - offset
              ? value.substring(start)
              : value.substring(start, value.offsetByCodePoints(start, length));
    }

    return new RegoString(ss);
  }

  @OpaBuiltin(
      name = "lower",
      description = "Returns the input string but with all characters in lower-case.",
      categories = {"strings"},
      args = {
        @OpaType(
            type = "string",
            name = "x",
            description = "string that is converted to lower-case")
      },
      result = @OpaType(type = "string", name = "y", description = "lower-case of x"))
  public RegoValue lower(EvaluationContext ctx, RegoValue[] args) {
    String x = getArg(args, 0, RegoString.class).getValue();
    return new RegoString(mapCase(x, false));
  }

  @OpaBuiltin(
      name = "concat",
      description = "Concatenates the elements of an array into a string using a delimiter",
      args = {
        @OpaType(type = "string", name = "delimiter", description = "string to use as a delimiter"),
        @OpaType(type = "any", name = "collection", description = "strings to join")
      },
      result = @OpaType(type = "string", name = "output", description = "the joined string"))
  public RegoValue concat(EvaluationContext ctx, RegoValue[] args) {
    String delimiter = getArg(args, 0, RegoString.class).getValue();
    RegoValue collection = args[1];
    Collection<RegoValue> c;
    if (collection instanceof RegoArray) {
      RegoArray ra = (RegoArray) collection;
      c = ra.getValue();
    } else if (collection instanceof RegoSet) {
      RegoSet rs = (RegoSet) collection;
      c = rs.getValue();
    } else {
      throw new TypeError("concat requires array or set but got " + collection.getTypeName())
          .withContext("operation", "concat")
          .withContext("arg", collection)
          .withContext("expectedTypes", List.of("array", "set"));
    }
    List<String> strings =
        c.stream().map(s -> ((RegoString) s).getValue()).collect(Collectors.toList());

    String joined = String.join(delimiter, strings);
    return new RegoString(joined);
  }

  @OpaBuiltin(
      name = "sprintf",
      description = "Returns a formatted string using Go fmt.Sprintf-style format specifiers",
      args = {
        @OpaType(type = "string", name = "format", description = "string with formatting verbs"),
        @OpaType(
            type = "array",
            name = "values",
            description = "arguments to format into formatting verbs",
            dynamic = @OpaDynamic(type = "any"))
      },
      result =
          @OpaType(
              type = "string",
              name = "output",
              description = "`format` formatted by the values in `values`"))
  public RegoValue sprintf(EvaluationContext ctx, RegoValue[] args) {
    String format = getArg(args, 0, RegoString.class).getValue();
    List<RegoValue> fmtArgs = getArg(args, 1, RegoArray.class).getValue();

    RegoValue[] argsArray = fmtArgs.toArray(new RegoValue[0]);
    String result = SprintfUtil.sprintf(format, argsArray);
    return new RegoString(result);
  }

  @OpaBuiltin(
      name = "split",
      description =
          "Split returns an array containing elements of the input string split on a delimiter.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "x", description = "string that is split"),
        @OpaType(type = "string", name = "delimiter", description = "delimiter used for splitting")
      },
      result =
          @OpaType(
              type = "array",
              name = "ys",
              description = "split parts",
              dynamic = @OpaDynamic(type = "string")))
  public RegoValue split(EvaluationContext ctx, RegoValue[] args) {
    String x = getArg(args, 0, RegoString.class).getValue();
    String delimiter = (getArg(args, 1, RegoString.class)).getValue();
    return new RegoArray(splitParts(x, delimiter, Integer.MAX_VALUE));
  }

  @OpaBuiltin(
      name = "strings.split_n",
      description =
          "Returns an array of at most `n` parts of `x` split on `delimiter`. If `n` is positive, returns the first `n` parts. If `n` is negative, returns the last `abs(n)` parts. "
              + "If `n` is zero, returns an empty array. If `abs(n)` exceeds the number of parts, all parts are returned.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "x", description = "string that is split"),
        @OpaType(type = "string", name = "delimiter", description = "delimiter used for splitting"),
        @OpaType(
            type = "number",
            name = "n",
            description = "number of parts to return; positive selects from the left, negative from the right, zero returns an empty array")
      },
      result =
          @OpaType(
              type = "array",
              name = "ys",
              description = "split parts",
              dynamic = @OpaDynamic(type = "string")))
  public RegoValue splitN(EvaluationContext ctx, RegoValue[] args) {
    String x = getArg(args, 0, RegoString.class).getValue();
    String delimiter = getArg(args, 1, RegoString.class).getValue();
    long n = getInt64Arg(args, 2);

    if (n >= 0) {
      // A string has at most length + 1 parts, so clamping n to an int drops none
      return new RegoArray(splitParts(x, delimiter, (int) Math.min(n, Integer.MAX_VALUE)));
    }
    // Parts are still found left to right, so "aaa" split on "aa" ends in "a", as in Go
    List<RegoValue> parts = splitParts(x, delimiter, Integer.MAX_VALUE);
    int start = (int) Math.max(parts.size() + n, 0);
    return new RegoArray(new ArrayList<>(parts.subList(start, parts.size())));
  }

  /**
   * Splits {@code x} on {@code delimiter} as Go's {@code strings.Split} does, keeping only the first
   * {@code max} parts. An empty delimiter splits {@code x} into its code points.
   */
  private static List<RegoValue> splitParts(String x, String delimiter, int max) {
    List<RegoValue> parts = new ArrayList<>();
    if (delimiter.isEmpty()) {
      int i = 0;
      while (i < x.length() && parts.size() < max) {
        int end = x.offsetByCodePoints(i, 1);
        parts.add(new RegoString(x.substring(i, end)));
        i = end;
      }
      return parts;
    }

    int start = 0;
    while (parts.size() < max) {
      int index = x.indexOf(delimiter, start);
      if (index < 0) {
        parts.add(new RegoString(x.substring(start)));
        break;
      }
      parts.add(new RegoString(x.substring(start, index)));
      start = index + delimiter.length();
    }
    return parts;
  }

  @OpaBuiltin(
      name = "replace",
      description = "Replace replaces all instances of a sub-string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "x", description = "string being processed"),
        @OpaType(type = "string", name = "old", description = "substring to replace"),
        @OpaType(type = "string", name = "new", description = "string to replace `old` with")
      },
      result =
          @OpaType(type = "string", name = "y", description = "string with replaced substrings"))
  public RegoValue replace(EvaluationContext ctx, RegoValue[] args) {
    String x = getArg(args, 0, RegoString.class).getValue();
    String oldStr = getArg(args, 1, RegoString.class).getValue();
    String newStr = getArg(args, 2, RegoString.class).getValue();

    String replaced = x.replace(oldStr, newStr);
    return new RegoString(replaced);
  }

  @OpaBuiltin(
      name = "startswith",
      description = "Returns true if the search string begins with the base string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "search", description = "search string"),
        @OpaType(type = "string", name = "base", description = "base string")
      },
      result =
          @OpaType(type = "boolean", name = "result", description = "result of the prefix check"))
  public RegoValue startsWith(EvaluationContext ctx, RegoValue[] args) {
    String base = getArg(args, 0, RegoString.class).getValue();
    String search = getArg(args, 1, RegoString.class).getValue();

    if (base.startsWith(search)) {
      return RegoBoolean.TRUE;
    } else {
      return RegoBoolean.FALSE;
    }
  }

  @OpaBuiltin(
      name = "endswith",
      description = "Returns true if the search string ends with the base string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "search", description = "search string"),
        @OpaType(type = "string", name = "base", description = "base string")
      },
      result =
          @OpaType(type = "boolean", name = "result", description = "result of the suffix check"))
  public RegoValue endsWith(EvaluationContext ctx, RegoValue[] args) {
    String base = getArg(args, 0, RegoString.class).getValue();
    String search = getArg(args, 1, RegoString.class).getValue();

    if (base.endsWith(search)) {
      return RegoBoolean.TRUE;
    } else {
      return RegoBoolean.FALSE;
    }
  }

  @OpaBuiltin(
      name = "format_int",
      description =
          "Returns the string representation of the number in the given base after rounding it down to an integer value.",
      categories = {"strings"},
      args = {
        @OpaType(type = "number", name = "number", description = "number to format"),
        @OpaType(
            type = "number",
            name = "base",
            description = "base of number representation to use")
      },
      result = @OpaType(type = "string", name = "output", description = "formatted number"))
  public RegoValue formatInt(EvaluationContext ctx, RegoValue[] args) {
    int base = getIntArg(args, 1);
    if (base != 2 && base != 8 && base != 10 && base != 16) {
      throw new TypeError("operand 2 must be one of {2, 8, 10, 16}");
    }

    String formatted;
    if (args[0] instanceof RegoInt32) {
      RegoInt32 ri = (RegoInt32) args[0];
      formatted = Integer.toString(ri.getValue(), base);
    } else if (args[0] instanceof RegoBigInt) {
      RegoBigInt ri = (RegoBigInt) args[0];
      formatted = ri.getValue().toString(base);
    } else if (args[0] instanceof RegoDecimal) {
      RegoDecimal rd = (RegoDecimal) args[0];
      // toBigInteger() truncates toward zero, matching OPA's round-down-to-integer semantics.
      formatted = BigDecimal.valueOf(rd.getValue()).toBigInteger().toString(base);
    } else {
      throw new UnsupportedOperationException(
          "Unsupported type for format_int operation: " + args[0].getClass().getSimpleName());
    }
    return new RegoString(formatted);
  }

  @OpaBuiltin(
      name = "strings.reverse",
      description = "Reverses a given string.",
      categories = {"strings"},
      args = {@OpaType(type = "string", name = "x", description = "string to reverse")},
      result = @OpaType(type = "string", name = "y", description = "reversed string"))
  public RegoValue reverse(EvaluationContext ctx, RegoValue[] args) {
    String x = getArg(args, 0, RegoString.class).getValue();
    String reversed = new StringBuilder(x).reverse().toString();
    return new RegoString(reversed);
  }

  @OpaBuiltin(
      name = "strings.count",
      description = "Returns the number of non-overlapping instances of a substring in a string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "search", description = "string to search in"),
        @OpaType(type = "string", name = "substring", description = "substring to look for")
      },
      result =
          @OpaType(
              type = "number",
              name = "output",
              description = "count of occurrences, `0` if not found"))
  public RegoValue count(EvaluationContext ctx, RegoValue[] args) {
    String search = getArg(args, 0, RegoString.class).getValue();
    String substring = getArg(args, 1, RegoString.class).getValue();

    int count = 0;
    int lastIdx = 0;

    if (substring == null || substring.isEmpty()) {
      return RegoInt32.of(search.codePointCount(0, search.length()) + 1);

    }

    while ((lastIdx = search.indexOf(substring, lastIdx)) != -1) {
      count++;
      lastIdx += substring.length();
    }

    return RegoInt32.of(count);
  }

  @OpaBuiltin(
      name = "indexof_n",
      description = "Returns a list of all the indexes of a substring contained inside a string.",
      categories = {"strings"},
      args = {
        @OpaType(type = "string", name = "haystack", description = "string to search in"),
        @OpaType(type = "string", name = "needle", description = "substring to look for")
      },
      result =
          @OpaType(
              type = "array",
              name = "output",
              description = "all indices at which `needle` occurs in `haystack`, may be empty",
              dynamic = @OpaDynamic(type = "number")))
  public RegoValue indexOfN(EvaluationContext ctx, RegoValue[] args) {
    String haystack = getArg(args, 0, RegoString.class).getValue();
    String needle = getArg(args, 1, RegoString.class).getValue();
    if (needle.isEmpty()) {
      throw new BuiltinError("empty search character");
    }

    List<RegoValue> indices = new ArrayList<>();
    int lastIdx = 0;
    while ((lastIdx = haystack.indexOf(needle, lastIdx)) != -1) {
      indices.add(RegoInt32.of(haystack.codePointCount(0, lastIdx)));
      lastIdx++;
    }
    return new RegoArray(indices);
  }

  @OpaBuiltin(
      name = "strings.any_suffix_match",
      description = "Returns true if any of the search strings ends with any of the base strings.",
      categories = {"strings"},
      args = {
        @OpaType(type = "any", name = "search", description = "search string(s)"),
        @OpaType(type = "any", name = "base", description = "base string(s)")
      },
      result =
          @OpaType(type = "boolean", name = "result", description = "result of the suffix check"))
  public RegoValue anySuffixMatch(EvaluationContext ctx, RegoValue[] args) {
    assertArgType(args, 0, RegoString.class, RegoSet.class, RegoArray.class);
    assertArgType(args, 1, RegoString.class, RegoSet.class, RegoArray.class);

    List<String> bases;
    if (args[0] instanceof RegoString) {
      bases = List.of(getArg(args, 0, RegoString.class).getValue());
    } else if (args[0] instanceof RegoArray) {
      bases = getStrings(getArg(args, 0, RegoArray.class), 1);
    } else if (args[0] instanceof RegoSet) {
      bases = getStrings(getArg(args, 0, RegoSet.class), 1);
    } else {
      throw new UnsupportedOperationException(
              "Unsupported type for strings.any_suffix_match operation: "
                      + args[0].getClass().getSimpleName());
    }

    List<String> matchers;
    if (args[1] instanceof RegoString) {
      matchers = List.of(getArg(args, 1, RegoString.class).getValue());
    } else if (args[1] instanceof RegoArray) {
      matchers = getStrings(getArg(args, 1, RegoArray.class), 2);
    } else if (args[1] instanceof RegoSet) {
      matchers = getStrings(getArg(args, 1, RegoSet.class), 2);
    } else {
      throw new UnsupportedOperationException(
          "Unsupported type for strings.any_suffix_match operation: "
              + args[0].getClass().getSimpleName());
    }

    for (String matcher : matchers) {
      for (String baseStr : bases) {
        if (baseStr.endsWith(matcher)) {
          return RegoBoolean.TRUE;
        }
      }
    }
    return RegoBoolean.FALSE;
  }

  @OpaBuiltin(
      name = "strings.any_prefix_match",
      description =
          "Returns true if any of the search strings begins with any of the base strings.",
      categories = {"strings"},
      args = {
        @OpaType(type = "any", name = "search", description = "search string(s)"),
        @OpaType(type = "any", name = "base", description = "base string(s)")
      },
      result =
          @OpaType(type = "boolean", name = "result", description = "result of the prefix check"))
  public RegoValue anyPrefixMatch(EvaluationContext ctx, RegoValue[] args) {
    assertArgType(args, 0, RegoString.class, RegoSet.class, RegoArray.class);
    assertArgType(args, 1, RegoString.class, RegoSet.class, RegoArray.class);

    List<String> bases;
    if (args[0] instanceof RegoString) {
      bases = List.of(getArg(args, 0, RegoString.class).getValue());
    } else if (args[0] instanceof RegoArray) {
      bases = getStrings(getArg(args, 0, RegoArray.class), 1);
    } else if (args[0] instanceof RegoSet) {
      bases = getStrings(getArg(args, 0, RegoSet.class), 1);
    } else {
      throw new UnsupportedOperationException(
          "Unsupported type for strings.any_prefix_match operation: "
              + args[0].getClass().getSimpleName());
    }

    List<String> matchers;
    if (args[1] instanceof RegoString) {
      matchers = List.of(getArg(args, 1, RegoString.class).getValue());
    } else if (args[1] instanceof RegoArray) {
      matchers = getStrings(getArg(args, 1, RegoArray.class), 2);
    } else if (args[1] instanceof RegoSet) {
      matchers = getStrings(getArg(args, 1, RegoSet.class), 2);
    } else {
      throw new UnsupportedOperationException(
          "Unsupported type for strings.any_prefix_match operation: "
              + args[0].getClass().getSimpleName());
    }

    for (String matcher : matchers) {
      for (String baseStr : bases) {
        if (baseStr.startsWith(matcher)) {
          return RegoBoolean.TRUE;
        }
      }
    }
    return RegoBoolean.FALSE;
  }

  private static List<String> getStrings(RegoCollection ra, int operand) {
    List<String> bases;
    bases = new ArrayList<>();
    for (RegoValue v : ra.valueStream().collect(Collectors.toList())) {
      if (v instanceof RegoString) {
        bases.add(((RegoString) v).getValue());
      } else {
        throw new TypeError("operand " + operand + " must be array of strings but got array containing " + v.getTypeName());
      }
    }
    return bases;
  }
}
