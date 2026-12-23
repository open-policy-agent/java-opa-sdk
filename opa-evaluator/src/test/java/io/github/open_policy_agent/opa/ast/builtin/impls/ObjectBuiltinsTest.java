package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Expected values come from {@code opa eval} (OPA 1.23.3). */
class ObjectBuiltinsTest {

  private static final RegoValue DEFAULT = new RegoString("dflt");
  private static final RegoValue TEN = RegoInt32.of(10);
  private static final RegoValue TWENTY = RegoInt32.of(20);

  private static RegoValue getAt(RegoValue index) {
    final RegoObject object = new RegoObject(Map.of(new RegoString("a"), new RegoArray(List.of(TEN, TWENTY))));
    final RegoArray path = new RegoArray(List.of(new RegoString("a"), index));
    return ObjectBuiltins.builtins().get("object.get").apply(new EvaluationContext.Builder().build(), new RegoValue[] {object, path, DEFAULT});
  }

  @Test
  void objectGetFindsTheElementAtAnIndexInsideTheArray() {
    assertEquals(TEN, getAt(RegoInt32.of(0)));
    assertEquals(TWENTY, getAt(RegoInt32.of(1)));
    assertEquals(TWENTY, getAt(new RegoBigInt(1L)));
  }

  @Test
  void objectGetFindsTheElementAtAWholeDecimalIndex() {
    assertEquals(TWENTY, getAt(new RegoDecimal(1.0)));
    assertEquals(TEN, getAt(new RegoDecimal(0.0)));
  }

  @Test
  void objectGetReturnsTheDefaultForAnIndexThatWrapsOrTruncates() {
    assertEquals(DEFAULT, getAt(new RegoBigInt(4294967296L)));
    assertEquals(DEFAULT, getAt(new RegoBigInt(-4294967296L)));
    assertEquals(DEFAULT, getAt(new RegoDecimal(1.5)));
  }
}
