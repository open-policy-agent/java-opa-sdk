package io.github.open_policy_agent.opa.ast.types;

import java.math.BigInteger;
import java.util.Map;
import java.util.regex.Pattern;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;

public final class TypeUtils {

  private static final int SCAN_BLOCK = 512;
  private static final Pattern JSON_NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
  // Up to this many characters, sign included, an integer string always fits a long.
  private static final int MAX_LONG_CHARS = 18;

  private enum Form {
    INTEGER,
    DECIMAL,
    OTHER
  }

  static Map<Class<?>, String> TYPES = Map.of(
          RegoArray.class, "array",
          RegoBigInt.class, "number",
          RegoBoolean.class, "boolean",
          RegoDecimal.class, "number",
          RegoInt32.class, "number",
          RegoNull.class, "null",
          RegoObject.class, "object",
          RegoSet.class, "set",
          RegoString.class, "string"
  );

  /**
   * Reads whole-number text the way OPA's {@code util.Atoi64} does: an optional sign, at most 19 more characters, and a single '.' that may
   * only be followed by zeros, so {@code 1.0} and {@code .} read but {@code 1e0}, {@code 1.5} and {@code 1.000000000000000000} do not.
   *
   * @param text the text
   * @return the value, or null when the text is not whole-number text in the range of a long
   */
  public static Long atoi64(String text) {
    int start = 0;
    final int length = text.length();
    if (length == 0) {
      return null;
    }
    final boolean negative = text.charAt(0) == '-';
    if (negative || text.charAt(0) == '+') {
      start = 1;
    }
    if (length == start || length - start > 19) {
      return null;
    }
    boolean pastDecimal = false;
    long n = 0;
    for (int i = start; i < length; i++) {
      final char c = text.charAt(i);
      if (c == '.') {
        if (pastDecimal) {
          return null;
        }
        pastDecimal = true;
      } else if (pastDecimal) {
        if (c != '0') {
          return null;
        }
      } else if (c < '0' || c > '9') {
        return null;
      } else {
        n = n * 10 + (c - '0');
      }
    }
    if (negative) {
      n = -n;
      return n > 0 ? null : n;
    }
    return n < 0 ? null : n;
  }

  /**
   * The value of a number OPA would accept as an integer operand or array index: by its text when it keeps one, otherwise by its value.
   *
   * @param number the number
   * @return the value, or null when the number is not a whole number in the range of a long
   */
  public static Long wholeNumber(RegoNumber number) {
    final String text = number.getSourceText();
    if (text != null) {
      return atoi64(text);
    }
    if (number instanceof RegoInt32) {
      return ((RegoInt32) number).getValue().longValue();
    } else if (number instanceof RegoBigInt) {
      final BigInteger value = ((RegoBigInt) number).getValue();
      return value.bitLength() < Long.SIZE ? value.longValue() : null;
    } else if (number instanceof RegoDecimal) {
      final double value = ((RegoDecimal) number).getValue();
      return value == Math.floor(value) && value >= -0x1p63 && value < 0x1p63 ? Long.valueOf((long) value) : null;
    }
    return null;
  }

  public static String getRegoTypeName(Class<?> clazz) {
    String name = TYPES.get(clazz);
    if (name == null) {
      return clazz.getSimpleName();
    }
    return name;
  }

  /** Whether the text is a number as JSON writes it, so it can be copied into JSON output unchanged. */
  public static boolean isJsonNumber(String text) {
    return JSON_NUMBER.matcher(text).matches();
  }

  /**
   * Checks if a double represents a whole number that can be safely cast to a long.
   *
   * @param d the double value to check
   * @return true if d is a whole number within the range of a long
   */
  public static boolean isWholeNumberInLongRange(double d) {
    return d == Math.floor(d)
        && !Double.isInfinite(d)
        && !Double.isNaN(d)
        && d >= Long.MIN_VALUE
        && d <= Long.MAX_VALUE;
  }

  /**
   * Converts a long value to the appropriate Rego integer type. Returns RegoInt32 for values that
   * fit in an int, otherwise RegoBigInt.
   *
   * @param longValue the long value to convert
   * @return RegoInt32 if the value fits in an int, otherwise RegoBigInt
   */
  public static RegoNumber longToRegoInteger(long longValue) {
    if (longValue >= Integer.MIN_VALUE && longValue <= Integer.MAX_VALUE) {
      return RegoInt32.of((int) longValue);
    } else {
      return new RegoBigInt(longValue);
    }
  }

  // Whole numbers written with a fraction or exponent compare as integers, but remember their
  // float text so sprintf formats them like OPA does. Fresh instances keep the RegoInt32 cache clean.
  private static RegoNumber floatTextInteger(long longValue, String text) {
    if (longValue >= Integer.MIN_VALUE && longValue <= Integer.MAX_VALUE) {
      RegoInt32 i = new RegoInt32(String.valueOf(longValue));
      i.setSourceText(text);
      return i;
    }
    RegoBigInt b = new RegoBigInt(longValue);
    b.setSourceText(text);
    return b;
  }

  /**
   * Replaces each unpaired surrogate with U+FFFD, as OPA does for text it decodes: a Go string
   * holds UTF-8, which has no lone surrogates. Valid surrogate pairs are kept, and a string
   * without any unpaired surrogate is returned as is.
   *
   * @param text text read from outside, such as decoded JSON
   * @return the text with every unpaired surrogate replaced
   */
  public static String replaceLoneSurrogates(String text) {
    final int length = text.length();
    // Copying blocks out lets the check run over a plain array, which stays fast whatever the string's encoding.
    final char[] block = new char[Math.min(length, SCAN_BLOCK)];
    for (int from = 0; from < length; from += block.length) {
      final int count = Math.min(block.length, length - from);
      text.getChars(from, from + count, block, 0);
      int surrogates = 0;
      for (int i = 0; i < count; i++) {
        surrogates |= (block[i] & 0xF800) == 0xD800 ? 1 : 0;
      }
      if (surrogates != 0) {
        return replaceSurrogates(text);
      }
    }
    return text;
  }

  private static String replaceSurrogates(String text) {
    final int length = text.length();
    StringBuilder out = null;
    int i = 0;
    while (i < length) {
      final char c = text.charAt(i);
      final boolean pair =
          Character.isHighSurrogate(c) && i + 1 < length && Character.isLowSurrogate(text.charAt(i + 1));
      if (!pair && Character.isSurrogate(c)) {
        if (out == null) {
          out = new StringBuilder(length).append(text, 0, i);
        }
        out.append('\uFFFD');
      } else if (out != null) {
        out.append(c);
        if (pair) {
          out.append(text.charAt(i + 1));
        }
      }
      i += pair ? 2 : 1;
    }
    return out == null ? text : out.toString();
  }

  /** Wraps decoded text in a {@link RegoString}, replacing unpaired surrogates. */
  public static RegoString decodedString(String text) {
    return new RegoString(replaceLoneSurrogates(text));
  }

  // The common forms are told apart by their characters, so no exception is thrown and swallowed.
  // Anything else, such as non-ASCII digits or padding, takes the general path.
  public static RegoValue parseStringToNumber(String number) {
    return switch (classify(number)) {
      case INTEGER -> number.length() <= MAX_LONG_CHARS ? parseInteger(number) : parseLongInteger(number);
      case DECIMAL -> parseDecimal(number);
      default -> parseGeneral(number);
    };
  }

  private static Form classify(String number) {
    final int length = number.length();
    if (length == 0) {
      return Form.OTHER;
    }
    int start = 0;
    final char first = number.charAt(0);
    if (first == '-' || first == '+') {
      start = 1;
      if (length == 1) {
        return Form.OTHER;
      }
    }
    boolean digitsOnly = true;
    for (int i = start; i < length; i++) {
      final char c = number.charAt(i);
      if (c >= '0' && c <= '9') {
        continue;
      }
      if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
        digitsOnly = false;
      } else {
        return Form.OTHER;
      }
    }
    return digitsOnly ? Form.INTEGER : Form.DECIMAL;
  }

  private static RegoValue parseInteger(String number) {
    try {
      return longToRegoInteger(Long.parseLong(number));
    } catch (NumberFormatException e) {
      return parseGeneral(number); // not reachable for a classified integer; kept as a safe fallback
    }
  }

  private static RegoValue parseLongInteger(String number) {
    try {
      final BigInteger value = new BigInteger(number);
      return value.bitLength() < Integer.SIZE ? RegoInt32.of(value.intValue()) : new RegoBigInt(value);
    } catch (NumberFormatException e) {
      return parseGeneral(number); // not reachable for a classified integer; kept as a safe fallback
    }
  }

  private static RegoValue parseDecimal(String number) {
    final double d;
    try {
      d = Double.parseDouble(number);
    } catch (NumberFormatException e) {
      throw new BuiltinError("invalid syntax");
    }
    return fromDouble(d, number);
  }

  private static RegoValue parseGeneral(String number) {
    // Try parsing as int first
    try {
      return RegoInt32.of(Integer.parseInt(number));
    } catch (NumberFormatException e) {
      // Try parsing as long/BigInteger
      try {
        return new RegoBigInt(new BigInteger(number));
      } catch (NumberFormatException e1) {
        // Parse as double
        return parseDecimal(number);
      }
    }
  }

  private static RegoValue fromDouble(double d, String number) {
    // Go parses numbers like "3.0" and "-42.0" as integers
    // Check if it's a whole number and convert to integer type
    // BUT only if it's within the range of a long (to avoid overflow)
    if (isWholeNumberInLongRange(d)) {
      return floatTextInteger((long) d, number);
    }

    return new RegoDecimal(d, number);
  }
}
