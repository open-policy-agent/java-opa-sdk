package io.github.open_policy_agent.opa.ir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoNull;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ast.types.TypeUtils;
import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Plans;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.policy.Static;
import io.github.open_policy_agent.opa.ir.policy.StringConst;
import io.github.open_policy_agent.opa.ir.stmts.DotStmt;
import io.github.open_policy_agent.opa.ir.stmts.ResultSetAddStmt;
import io.github.open_policy_agent.opa.ir.vals.LocalVal;
import io.github.open_policy_agent.opa.ir.vals.StringIndexVal;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** DotStmt on an array: only an integer key inside the array finds an element, anything else is undefined. */
class DotStmtArrayTest {

  private static final int INPUT = 0;
  private static final int DATA = 1;
  private static final int ARRAY = 2;
  private static final int KEY = 3;
  private static final int OUT = 4;

  private static final RegoValue TEN = RegoInt32.of(10);
  private static final RegoValue TWENTY = RegoInt32.of(20);

  private static Operand local(int index) {
    return new Operand(new LocalVal(index));
  }

  private static Operand string(int index) {
    return new Operand(new StringIndexVal(index));
  }

  private static RegoValue[] lookUp(RegoValue key, RegoValue... elements) {
    final RegoObject input = new RegoObject();
    input.setProp(new RegoString("arr"), new RegoArray(Arrays.asList(elements)));
    input.setProp(new RegoString("k"), key);
    final Static strings = new Static(List.of(new StringConst("arr"), new StringConst("k")), List.of(), List.of());
    final Block block =
        new Block(
            List.of(
                new DotStmt(local(INPUT), string(0), ARRAY),
                new DotStmt(local(INPUT), string(1), KEY),
                new DotStmt(local(ARRAY), local(KEY), OUT),
                new ResultSetAddStmt(OUT)));
    final Policy policy = new Policy(strings, new Plans(List.of(new Plan("p", List.of(block)))), null);
    final Evaluator evaluator = new Evaluator.Builder().withPolicy(policy).build();
    return evaluator.evaluate(new EvaluationContext.Builder().withEntrypoint("p").build(), input, new RegoObject());
  }

  private static void assertUndefined(RegoValue key) {
    assertEquals(0, lookUp(key, TEN, TWENTY).length);
  }

  @Test
  void anIndexInsideTheArrayFindsTheElement() {
    assertArrayEquals(new RegoValue[] {TWENTY}, lookUp(RegoInt32.of(1), TEN, TWENTY));
  }

  @Test
  void aBigIntIndexInsideTheArrayFindsTheElement() {
    assertArrayEquals(new RegoValue[] {TWENTY}, lookUp(new RegoBigInt(1L), TEN, TWENTY));
  }

  @Test
  void aNullElementGivesNull() {
    assertArrayEquals(new RegoValue[] {RegoNull.INSTANCE}, lookUp(RegoInt32.of(0), (RegoValue) null));
  }

  @Test
  void anIndexPastTheEndIsUndefined() {
    assertUndefined(RegoInt32.of(2));
  }

  @Test
  void aNegativeIndexIsUndefined() {
    assertUndefined(RegoInt32.of(-1));
  }

  @Test
  void aNegativeBigIntIsUndefined() {
    assertUndefined(new RegoBigInt(-1L));
  }

  @Test
  void aBigIntThatWrapsToAValidIndexIsUndefined() {
    assertUndefined(new RegoBigInt(4294967296L));
  }

  @Test
  void aBigIntThatWrapsNegativeIsUndefined() {
    assertUndefined(new RegoBigInt(2147483648L));
  }

  @Test
  void aBigIntBeyondLongIsUndefined() {
    assertUndefined(new RegoBigInt(BigInteger.TWO.pow(70)));
  }

  @Test
  void anArrayKeyContainedInTheArrayIsUndefined() {
    final RegoArray key = new RegoArray(List.of(TEN));
    assertEquals(0, lookUp(key, key, TWENTY).length);
  }

  @Test
  void anArrayKeyNotInTheArrayIsUndefined() {
    assertUndefined(new RegoArray(List.of(TEN)));
  }

  @Test
  void anObjectKeyIsUndefined() {
    assertUndefined(new RegoObject());
  }

  @Test
  void aNullKeyIsUndefined() {
    assertUndefined(RegoNull.INSTANCE);
  }

  @Test
  void aSetKeyIsUndefined() {
    assertUndefined(new RegoSet(false));
  }

  @Test
  void aStringKeyIsUndefined() {
    assertUndefined(new RegoString("a"));
  }

  @Test
  void aBooleanKeyIsUndefined() {
    assertUndefined(RegoBoolean.TRUE);
  }

  @Test
  void aWholeDecimalInsideTheArrayFindsTheElement() {
    assertArrayEquals(new RegoValue[] {TWENTY}, lookUp(new RegoDecimal(1.0), TEN, TWENTY));
    assertArrayEquals(new RegoValue[] {TEN}, lookUp(new RegoDecimal(0.0), TEN, TWENTY));
  }

  @ParameterizedTest
  @ValueSource(doubles = {1.5, -0.5, 2.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
  void aDecimalThatIsNotAnIndexInsideTheArrayIsUndefined(double key) {
    assertUndefined(new RegoDecimal(key));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1e0", "1E0", "1.0e0", "0.1e1", "10e-1"})
  void aKeyWrittenWithAnExponentIsUndefined(String text) {
    assertUndefined(TypeUtils.parseStringToNumber(text));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1", "1.0", "1.00", "-0", "-0.0", "+1", "01"})
  void aKeyWrittenWithoutAnExponentFindsTheElement(String text) {
    final RegoValue expected = text.startsWith("-0") ? TEN : TWENTY;
    assertArrayEquals(new RegoValue[] {expected}, lookUp(TypeUtils.parseStringToNumber(text), TEN, TWENTY));
  }

  @Test
  void anElementOfADataArrayIsStillDataDerived() {
    final RegoObject element = new RegoObject();
    element.setProp(new RegoString("2"), new RegoString("x"));
    final RegoObject data = new RegoObject();
    data.setProp(new RegoString("arr"), new RegoArray(List.of(element)));
    final RegoObject input = new RegoObject();
    input.setProp(new RegoString("i"), RegoInt32.of(0));
    input.setProp(new RegoString("n"), RegoInt32.of(2));
    final Static strings = new Static(List.of(new StringConst("arr"), new StringConst("i"), new StringConst("n")), List.of(), List.of());
    final Block block =
        new Block(
            List.of(
                new DotStmt(local(DATA), string(0), 5),
                new DotStmt(local(INPUT), string(1), 6),
                new DotStmt(local(5), local(6), 7),
                new DotStmt(local(INPUT), string(2), 8),
                new DotStmt(local(7), local(8), OUT),
                new ResultSetAddStmt(OUT)));
    final Policy policy = new Policy(strings, new Plans(List.of(new Plan("p", List.of(block)))), null);
    final Evaluator evaluator = new Evaluator.Builder().withPolicy(policy).build();

    final RegoValue[] results = evaluator.evaluate(new EvaluationContext.Builder().withEntrypoint("p").build(), input, data);

    assertArrayEquals(new RegoValue[] {new RegoString("x")}, results);
  }
}
