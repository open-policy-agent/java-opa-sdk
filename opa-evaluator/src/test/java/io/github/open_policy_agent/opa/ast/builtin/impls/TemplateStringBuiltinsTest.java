package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoNull;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ir.EvalConflictError;
import io.github.open_policy_agent.opa.ir.EvalInternalError;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;

import org.junit.jupiter.api.Test;

class TemplateStringBuiltinsTest {

  private static final EvaluationContext CTX = new EvaluationContext.Builder().build();

  @Test
  void primitivePartsRenderedInline() {
    final RegoValue result = render(new RegoString("a "), RegoInt32.of(1), new RegoDecimal(1.5), RegoBoolean.TRUE, RegoNull.INSTANCE);

    assertEquals(new RegoString("a 11.5truenull"), result);
  }

  @Test
  void setPartRendersItsSingleValue() {
    final RegoValue result = render(new RegoString("hi "), setOf(new RegoString("bob")), new RegoString(" "), setOf(setOf(new RegoString("x"))));

    assertEquals(new RegoString("hi bob {\"x\"}"), result);
  }

  @Test
  void emptySetPartRendersUndefined() {
    assertEquals(new RegoString("x=<undefined>"), render(new RegoString("x="), new RegoSet(false)));
  }

  @Test
  void multiValueSetPartIsConflict() {
    final EvalConflictError e = assertThrows(EvalConflictError.class, () -> render(setOf(RegoInt32.of(1), RegoInt32.of(2))));

    assertEquals("eval_conflict_error: template-strings must not produce multiple outputs", e.getMessage());
  }

  @Test
  void illegalPartReportedBeforeConflict() {
    final EvalInternalError e = assertThrows(EvalInternalError.class, () -> render(setOf(RegoInt32.of(1), RegoInt32.of(2)), new RegoObject()));

    assertEquals("eval_internal_error: illegal argument type: object", e.getMessage());
  }

  @Test
  void nonArrayOperandIsTypeError() {
    final TypeError e = assertThrows(TypeError.class, () -> TemplateStringBuiltins.templateString(CTX, new RegoValue[] {new RegoString("x")}));

    assertEquals("eval_type_error: operand 1 must be array but got string", e.getMessage());
  }

  private static RegoValue render(RegoValue... parts) {
    final RegoArray arr = new RegoArray();
    for (RegoValue p : parts) {
      arr.addValue(p);
    }
    return TemplateStringBuiltins.templateString(CTX, new RegoValue[] {arr});
  }

  private static RegoSet setOf(RegoValue... values) {
    final RegoSet set = new RegoSet(false);
    for (RegoValue v : values) {
      set.addValue(v);
    }
    return set;
  }
}
