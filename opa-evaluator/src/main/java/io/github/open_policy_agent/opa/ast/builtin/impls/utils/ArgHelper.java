package io.github.open_policy_agent.opa.ast.builtin.impls.utils;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoCollection;
import io.github.open_policy_agent.opa.ast.types.RegoNumber;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ast.types.TypeUtils;
import io.github.open_policy_agent.opa.rego.TypeError;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.stream.Collectors;

public class ArgHelper {
  public static <T extends RegoValue> T getArg(RegoValue[] args, int index, Class<T> clazz) {
    RegoValue arg = args[index];

    if (!clazz.isInstance(arg)) {
      if (clazz.equals(RegoCollection.class)) {
        throw new TypeError("operand " +
                (index + 1) +
                " must be one of {" +
                TypeUtils.getRegoTypeName(RegoSet.class) +
                ", " +
                TypeUtils.getRegoTypeName(RegoArray.class) +
                "} but got " +
                arg.getTypeName());
      }

      throw new TypeError("operand " +
              (index + 1) +
              " must be " +
              TypeUtils.getRegoTypeName(clazz) +
              " but got " +
              arg.getTypeName());
    }

    return clazz.cast(arg);
  }

  /**
   * Reads an integer argument that has to fit an int. Integers computed at runtime (e.g. by
   * {@code plus}) are not {@code RegoInt32}, so this accepts any integer-valued {@code RegoNumber}.
   */
  public static int getIntArg(RegoValue[] args, int index) {
    RegoNumber n = getArg(args, index, RegoNumber.class);
    if (n.isDecimal()) {
      throw new TypeError("operand " + (index + 1) + " must be integer number but got floating-point number");
    }

    BigInteger value = n.getBigIntValue();
    if (value.bitLength() > 31) {
      throw new TypeError("operand " + (index + 1) + " must be an integer that fits 32 bits");
    }
    return value.intValue();
  }

  /**
   * Reads an integer argument as OPA's {@code builtins.IntOperand} does, which reads the number's
   * text as a Go int64. A whole number written with a fraction ({@code 2.0}) is accepted, but not
   * one written with an exponent ({@code 1e2}) or longer than 19 characters after its sign.
   */
  public static long getInt64Arg(RegoValue[] args, int index) {
    RegoNumber n = getArg(args, index, RegoNumber.class);
    String text = n.getSourceText();
    Long value;
    if (text != null) {
      value = atoi64(text);
    } else if (n.isDecimal()) {
      // Go writes a computed whole number without a fraction, so it reads as an int64
      double d = n.getDecimalValue();
      value = d == Math.rint(d) && d >= -0x1p63 && d < 0x1p63 ? Long.valueOf((long) d) : null;
    } else {
      BigInteger big = n.getBigIntValue();
      value = big.bitLength() < Long.SIZE ? Long.valueOf(big.longValue()) : null;
    }
    if (value == null) {
      throw new TypeError("operand " + (index + 1) + " must be integer number but got floating-point number");
    }
    return value;
  }

  /** Go's {@code util.Atoi64}: the int64 that {@code s} is written as, or {@code null}. */
  private static Long atoi64(String s) {
    int start = 0;
    boolean negative = false;
    if (!s.isEmpty() && (s.charAt(0) == '-' || s.charAt(0) == '+')) {
      negative = s.charAt(0) == '-';
      start = 1;
    }
    int length = s.length() - start;
    if (length == 0 || length > 19) {
      return null;
    }

    boolean pastDecimal = false;
    long n = 0;
    for (int i = start; i < s.length(); i++) {
      char ch = s.charAt(i);
      if (ch == '.') {
        if (pastDecimal) {
          return null;
        }
        pastDecimal = true;
        continue;
      }
      int digit = ch - '0';
      if (pastDecimal) {
        if (digit != 0) {
          return null;
        }
        continue;
      }
      if (digit < 0 || digit > 9) {
        return null;
      }
      n = n * 10 + digit;
    }
    // At most 19 digits wrap past the int64 range at most once, so the sign shows an overflow
    if (!negative && n < 0) {
      return null;
    }
    if (negative) {
      n = -n;
      if (n > 0) {
        return null;
      }
    }
    return n;
  }

  public static void assertArgType(RegoValue[] args, int index, Class<?>... clazzs) {
    assertArgType(args[index], index, clazzs);
  }

  public static void assertArgType(RegoValue arg, int index, Class<?>... clazzs) {
    for (Class<?> clazz : clazzs) {
      if (clazz.isInstance(arg)) {
        return;
      }
    }

    StringBuilder sb = new StringBuilder();
    sb.append("operand ");
    sb.append(index + 1);
    sb.append(" must be one of {");

    sb.append(
            Arrays.stream(clazzs)
                    .map(TypeUtils::getRegoTypeName)
                    .collect(Collectors.joining(", "))
    );

    sb.append("} but got ");
    sb.append(arg.getTypeName());

    throw new TypeError(sb.toString());
  }
}
