package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
import io.github.open_policy_agent.opa.ast.builtin.BuiltinRegistry;
import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ast.types.TypeUtils;
import io.github.open_policy_agent.opa.ir.Evaluator;
import io.github.open_policy_agent.opa.ir.Operand;
import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Plans;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.stmts.AssignIntStmt;
import io.github.open_policy_agent.opa.ir.stmts.CallStmt;
import io.github.open_policy_agent.opa.ir.stmts.ReturnLocalStmt;
import io.github.open_policy_agent.opa.ir.vals.LocalVal;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Edge cases beyond the upstream fixtures; constant results checked with {@code opa eval} 1.23.3. */
class BitsBuiltinsTest {

  private static final BuiltinRegistry REGISTRY = BuiltinRegistry.allCapabilities();

  @ParameterizedTest
  @CsvSource({
    "and, 2.0, 3, 2",
    "or, 2, 1.0, 3",
    "xor, 3.0, 2.0, 1",
    "lsh, 1.0, 2.0, 4",
    "rsh, 8.0, 2.0, 2",
    "lsh, -3, 2, -12",
    "rsh, -3, 1, -2",
    "and, -1099511627776, 1099511627775, 0",
    "or, -1099511627776, 1, -1099511627775",
    "xor, -1099511627776, 1, -1099511627775",
    "or, 123456789012345678901234567890, 0, 123456789012345678901234567890",
    "or, 9007199254740993.0, 0, 9007199254740993",
    "or, 1e30, 0, 1000000000000000000000000000000",
    "rsh, 8, 2147483648, 0",
    "rsh, -8, 2147483648, -1",
    "rsh, -8, 18446744073709551615, -1",
    "lsh, 0, 18446744073709551615, 0",
    "lsh, 3, 18446744073709551616, 3",
    "lsh, 3, 18446744073709551618, 12",
    "rsh, 8, 18446744073709551617, 4",
    "rsh, -1, 0, -1",
    "lsh, 3, -0.0, 3"
  })
  void binaryOperations(String name, String x, String y, String expected) {
    assertEquals(number(expected), call(name, number(x), number(y)));
  }

  @ParameterizedTest
  @CsvSource({
    "0, -1",
    "5.0, -6",
    "-1, 0",
    "2147483647, -2147483648",
    "-2147483649, 2147483648",
    "9223372036854775808, -9223372036854775809"
  })
  void negatesIntegers(String x, String expected) {
    assertEquals(number(expected), call("negate", number(x)));
  }

  @ParameterizedTest
  @CsvSource({"and, 2", "or, 3", "xor, 1", "lsh, 16", "rsh, 0"})
  void acceptsWholeDoublesInBothOperands(String name, int expected) {
    assertEquals(RegoInt32.of(expected), call(name, new RegoDecimal(2.0), new RegoDecimal(3.0)));
  }

  @Test
  void wholeDoublesDoNotNarrowThroughLong() {
    assertEquals(number("-6"), call("negate", new RegoDecimal(5.0)));
    assertEquals(number("-9223372036854775809"), call("negate", new RegoDecimal(0x1p63)));
    assertEquals(number("100000000000000016384"), call("or", new RegoDecimal(Math.nextUp(1e20)), RegoInt32.of(0)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"and", "or", "xor", "lsh", "rsh", "negate"})
  void rejectsFractionalAndNonfiniteValues(String name) {
    for (double value : new double[] {2.5, -2.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
      TypeError error = assertThrows(TypeError.class, () -> call(name, new RegoDecimal(value), RegoInt32.of(1)));
      assertEquals("eval_type_error: operand 1 must be integer number but got floating-point number", error.getMessage());
    }
    TypeError wrongType = assertThrows(TypeError.class, () -> call(name, new RegoString("2"), RegoInt32.of(1)));
    assertEquals("eval_type_error: operand 1 must be integer but got string", wrongType.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"and", "or", "xor", "lsh", "rsh"})
  void validatesTheSecondOperand(String name) {
    TypeError fraction = assertThrows(TypeError.class, () -> call(name, RegoInt32.of(1), new RegoDecimal(2.5)));
    assertEquals("eval_type_error: operand 2 must be integer number but got floating-point number", fraction.getMessage());
    TypeError wrongType = assertThrows(TypeError.class, () -> call(name, RegoInt32.of(1), new RegoString("2")));
    assertEquals("eval_type_error: operand 2 must be integer but got string", wrongType.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"2.00000000000000000001", "9007199254740992.5", "1e-400"})
  void rejectsFractionsEvenIfTheDoubleRoundedToAnInteger(String text) {
    assertThrows(TypeError.class, () -> call("negate", number(text)));
    assertThrows(TypeError.class, () -> call("lsh", RegoInt32.of(1), number(text)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"lsh", "rsh"})
  void rejectsNegativeShiftsBeforeConvertingToUint64(String name) {
    for (String shift : new String[] {"-1", "-1.0", "-18446744073709551616"}) {
      TypeError error = assertThrows(TypeError.class, () -> call(name, RegoInt32.of(0), number(shift)));
      assertEquals("eval_type_error: operand 2 must be an unsigned integer number but got a negative integer", error.getMessage());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "1, 2147483647",
    "1, 2147483648",
    "-1, 2147483647",
    "-2, 2147483646",
    "1, 18446744073709551615"
  })
  void oversizedLeftShiftsRaiseBuiltinErrors(String x, String s) {
    BuiltinError error = assertThrows(BuiltinError.class, () -> call("lsh", number(x), number(s)));
    assertEquals("eval_builtin_error: operand 2 shift of " + s + " bits is too large", error.getMessage());
  }

  @Test
  void resultsUseTheSmallestIntegerRepresentation() {
    RegoValue min = call("negate", number("2147483647"));
    assertInstanceOf(RegoInt32.class, min);
    assertEquals(number("-2147483648"), min);
    RegoValue big = call("lsh", RegoInt32.of(1), RegoInt32.of(31));
    assertInstanceOf(RegoBigInt.class, big);
    assertEquals(number("2147483648"), big);
    assertInstanceOf(RegoInt32.class, call("rsh", big, RegoInt32.of(1)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"2.5", "-1", "2147483647"})
  void invalidShiftsAreUndefinedUnlessStrict(String shift) {
    Evaluator evaluator = shiftEvaluator();
    EvaluationContext lenient = new EvaluationContext.Builder().withEntrypoint("test").build();
    EvaluationContext strict = new EvaluationContext.Builder().withEntrypoint("test").withStrictBuiltinErrors().build();
    RegoValue input = number(shift);

    assertEquals(0, evaluator.evaluate(lenient, input, new RegoObject()).length);
    if (shift.equals("2147483647")) {
      BuiltinError error = assertThrows(BuiltinError.class, () -> evaluator.evaluate(strict, input, new RegoObject()));
      assertEquals("eval_builtin_error: bits.lsh: operand 2 shift of 2147483647 bits is too large", error.getMessage());
    } else {
      assertThrows(TypeError.class, () -> evaluator.evaluate(strict, input, new RegoObject()));
    }
    // Prove the plan executes the registered builtin and an error does not poison later evaluations.
    assertArrayEquals(new RegoValue[] {RegoInt32.of(4)}, evaluator.evaluate(lenient, new RegoDecimal(2.0), new RegoObject()));
  }

  private static Evaluator shiftEvaluator() {
    Block block = new Block(List.of(
        new AssignIntStmt(1L, 2),
        new CallStmt("bits.lsh", List.of(new Operand(new LocalVal(2)), new Operand(new LocalVal(0))), 3),
        new ReturnLocalStmt(3)));
    Policy policy = new Policy(null, new Plans(List.of(new Plan("test", List.of(block)))), null);
    return new Evaluator.Builder().withPolicy(policy).withBuiltinRegistry(REGISTRY).build();
  }

  private static RegoValue number(String text) {
    return TypeUtils.parseStringToNumber(text);
  }

  private static RegoValue call(String name, RegoValue... args) {
    return REGISTRY.getBuiltIn("bits." + name).apply(new EvaluationContext.Builder().build(), args);
  }
}
