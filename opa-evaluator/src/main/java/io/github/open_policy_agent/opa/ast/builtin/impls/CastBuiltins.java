package io.github.open_policy_agent.opa.ast.builtin.impls;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import java.util.function.BiFunction;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoNull;
import io.github.open_policy_agent.opa.ast.types.RegoNumber;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ast.types.TypeUtils;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;

public class CastBuiltins {

  // OPA's limit on the binary exponent of a number, maxNumberExp in v1/ast/term.go
  private static final int MAX_BINARY_EXPONENT = 100_000;
  // A decimal digit takes at most 4 bits, so this many digits plus this large an exponent stay well within the limit
  private static final int SMALL_EXPONENT = MAX_BINARY_EXPONENT / 8;

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    CastBuiltins instance = new CastBuiltins();
    return Map.of("to_number", instance::toNumber);
  }

  @OpaBuiltin(
          name = "to_number",
          description =
                  "Converts a string, bool, or number value to a number: Strings are converted to numbers using `strconv.Atoi`, Boolean `false` is converted to 0 and `true` is converted to 1.",
          categories = {"conversions"},
          args = {@OpaType(type = "any", name = "x", description = "value to convert")},
          result =
          @OpaType(
                  type = "number",
                  name = "num",
                  description = "the numeric representation of `x`"))
  public RegoValue toNumber(EvaluationContext ctx, RegoValue[] args) {

    if (args[0] instanceof RegoNumber) {
      return args[0];
    } else if (args[0] == null || args[0] instanceof RegoNull) {
      return new RegoBigInt(new BigInteger("0"));
    } else if (args[0] instanceof RegoBoolean) {
      if (((RegoBoolean) args[0]).getValue()) {
        return RegoInt32.of(1);
      } else {
        return RegoInt32.of(0);
      }
    } else if (args[0] instanceof RegoString) {
      String s = ((RegoString) args[0]).getValue();
      String sLower = s.toLowerCase();
      if (sLower.equals("nan") || sLower.equals("-nan") || sLower.equals("+nan")
              || sLower.equals("inf") || sLower.equals("-inf") || sLower.equals("+inf")
              || sLower.equals("infinity") || sLower.equals("-infinity") || sLower.equals("+infinity")) {
        throw new TypeError("operand 1 must be valid number string but got " + s);
      }
      try {
        RegoValue result = TypeUtils.parseStringToNumber(s);
        if (result instanceof RegoDecimal) {
          double d = ((RegoDecimal) result).getValue();
          if (Double.isNaN(d) || Double.isInfinite(d)) {
            throw new TypeError("operand 1 must be valid number string but got " + s);
          }
        }
        checkExponent(s);
        return result;
      } catch (BuiltinError e) {
        throw e;
      }
    } else {
      throw new TypeError("expected number, boolean, or string, got " + args[0].getTypeName());
    }
  }

  /**
   * Rejects a number too close to zero for OPA, as {@code ast.NumberChecked} does. Numbers too far from
   * zero are infinite as a double, so they are rejected before this.
   */
  private static void checkExponent(String number) {
    final int marker = Math.max(number.indexOf('e'), number.indexOf('E'));
    if (marker < 0 || number.indexOf('x') >= 0 || number.indexOf('X') >= 0) {
      return; // no exponent, or a hexadecimal float, where 'e' is a digit
    }
    final BigDecimal mantissa;
    final long exponent;
    try {
      exponent = Long.parseLong(number.substring(marker + 1));
      if (marker < SMALL_EXPONENT && exponent > -SMALL_EXPONENT) {
        return;
      }
      mantissa = new BigDecimal(number.substring(0, marker));
    } catch (NumberFormatException e) {
      throw new BuiltinError("invalid number: invalid float");
    }
    // The first check keeps a huge exponent from being written out in full by the second.
    if (mantissa.signum() != 0
        && (exponent < -MAX_BINARY_EXPONENT - marker || isBelowLimit(mantissa.scaleByPowerOfTen((int) exponent)))) {
      throw new BuiltinError("invalid number: number too big");
    }
  }

  // A value with binary exponent e is at least 2^(e-1)
  private static boolean isBelowLimit(BigDecimal value) {
    return value.abs().multiply(BigDecimal.valueOf(2).pow(MAX_BINARY_EXPONENT + 1)).compareTo(BigDecimal.ONE) < 0;
  }
}
