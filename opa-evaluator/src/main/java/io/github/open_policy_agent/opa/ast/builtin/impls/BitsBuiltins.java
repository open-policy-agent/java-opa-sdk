package io.github.open_policy_agent.opa.ast.builtin.impls;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoNumber;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import java.util.function.BiFunction;

public class BitsBuiltins {

  private static final BigInteger UINT64_MASK = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    return Map.of(
        "bits.and", BitsBuiltins::and,
        "bits.or", BitsBuiltins::or,
        "bits.xor", BitsBuiltins::xor,
        "bits.negate", BitsBuiltins::negate,
        "bits.lsh", BitsBuiltins::lsh,
        "bits.rsh", BitsBuiltins::rsh);
  }

  @OpaBuiltin(
      name = "bits.and",
      description = "Returns the bitwise AND of two integers.",
      categories = {"bits"},
      args = {
        @OpaType(type = "number", name = "x", description = "the first integer"),
        @OpaType(type = "number", name = "y", description = "the second integer")
      },
      result = @OpaType(type = "number", name = "z", description = "the bitwise AND of x and y"))
  static RegoValue and(EvaluationContext ctx, RegoValue[] args) {
    return integer(operand(args, 0).and(operand(args, 1)));
  }

  @OpaBuiltin(
      name = "bits.or",
      description = "Returns the bitwise OR of two integers.",
      categories = {"bits"},
      args = {
        @OpaType(type = "number", name = "x", description = "the first integer"),
        @OpaType(type = "number", name = "y", description = "the second integer")
      },
      result = @OpaType(type = "number", name = "z", description = "the bitwise OR of x and y"))
  static RegoValue or(EvaluationContext ctx, RegoValue[] args) {
    return integer(operand(args, 0).or(operand(args, 1)));
  }

  @OpaBuiltin(
      name = "bits.xor",
      description = "Returns the bitwise XOR of two integers.",
      categories = {"bits"},
      args = {
        @OpaType(type = "number", name = "x", description = "the first integer"),
        @OpaType(type = "number", name = "y", description = "the second integer")
      },
      result = @OpaType(type = "number", name = "z", description = "the bitwise XOR of x and y"))
  static RegoValue xor(EvaluationContext ctx, RegoValue[] args) {
    return integer(operand(args, 0).xor(operand(args, 1)));
  }

  @OpaBuiltin(
      name = "bits.negate",
      description = "Returns the bitwise negation of an integer.",
      categories = {"bits"},
      args = {@OpaType(type = "number", name = "x", description = "the integer to negate")},
      result = @OpaType(type = "number", name = "y", description = "the bitwise negation of x"))
  static RegoValue negate(EvaluationContext ctx, RegoValue[] args) {
    return integer(operand(args, 0).not());
  }

  @OpaBuiltin(
      name = "bits.lsh",
      description = "Returns an integer shifted left by the given number of bits.",
      categories = {"bits"},
      args = {
        @OpaType(type = "number", name = "x", description = "the integer to shift"),
        @OpaType(type = "number", name = "s", description = "the number of bits to shift")
      },
      result = @OpaType(type = "number", name = "y", description = "x shifted left by s bits"))
  static RegoValue lsh(EvaluationContext ctx, RegoValue[] args) {
    BigInteger x = operand(args, 0);
    BigInteger s = shift(args);
    if (x.signum() == 0) {
      return RegoInt32.of(0);
    }
    // BigInteger limits the magnitude, including negative powers of two, to Integer.MAX_VALUE bits.
    if (s.compareTo(BigInteger.valueOf(Integer.MAX_VALUE - x.abs().bitLength())) > 0) {
      throw new BuiltinError("operand 2 shift of " + s + " bits is too large");
    }
    return integer(x.shiftLeft(s.intValue()));
  }

  @OpaBuiltin(
      name = "bits.rsh",
      description = "Returns an integer shifted right by the given number of bits.",
      categories = {"bits"},
      args = {
        @OpaType(type = "number", name = "x", description = "the integer to shift"),
        @OpaType(type = "number", name = "s", description = "the number of bits to shift")
      },
      result = @OpaType(type = "number", name = "y", description = "x shifted right by s bits"))
  static RegoValue rsh(EvaluationContext ctx, RegoValue[] args) {
    BigInteger x = operand(args, 0);
    BigInteger s = shift(args);
    if (s.compareTo(BigInteger.valueOf(x.bitLength())) >= 0) {
      return RegoInt32.of(x.signum() < 0 ? -1 : 0);
    }
    return integer(x.shiftRight(s.intValue()));
  }

  private static BigInteger shift(RegoValue[] args) {
    BigInteger s = operand(args, 1);
    if (s.signum() < 0) {
      throw new TypeError("operand 2 must be an unsigned integer number but got a negative integer");
    }
    // OPA converts the nonnegative count with uint(b.Uint64()) on its 64-bit targets.
    return s.and(UINT64_MASK);
  }

  @SuppressWarnings("PMD.AvoidDecimalLiteralsInBigDecimalConstructor")
  private static BigInteger operand(RegoValue[] args, int index) {
    if (!(args[index] instanceof RegoNumber n)) {
      throw new TypeError("operand " + (index + 1) + " must be integer but got " + args[index].getTypeName());
    }
    try {
      // Preserve the exact value of plan constants, even when their double representation rounded.
      if (n.getSourceText() != null) {
        return new BigDecimal(n.getSourceText()).toBigIntegerExact();
      }
      if (n.isDecimal()) {
        // Convert the actual double, without narrowing to long or rounding via Double.toString.
        return new BigDecimal(n.getDecimalValue()).toBigIntegerExact();
      }
      return n.getBigIntValue();
    } catch (ArithmeticException | NumberFormatException e) {
      throw new TypeError("operand " + (index + 1) + " must be integer number but got floating-point number");
    }
  }

  private static RegoValue integer(BigInteger value) {
    return value.bitLength() < Integer.SIZE ? RegoInt32.of(value.intValue()) : new RegoBigInt(value);
  }
}
