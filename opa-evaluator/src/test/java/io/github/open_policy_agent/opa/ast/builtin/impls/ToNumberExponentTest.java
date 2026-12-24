package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
import io.github.open_policy_agent.opa.ast.builtin.BuiltinRegistry;
import io.github.open_policy_agent.opa.ast.types.RegoNumber;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The exponents {@code to_number} accepts. Expected results are what {@code opa eval} (OPA 1.23.2) gives. */
class ToNumberExponentTest {

  private static final BuiltinRegistry REGISTRY = BuiltinRegistry.allCapabilities();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1e-1000001", "1E-1000001", "+1e-1000001", "-1e-1000001", "1.5e-2147483649",
        "1e-30104", "-1e-30104", "4.9e-30104", "0.0004e-30100"
      })
  void rejectsAnExponentThatIsTooBig(String text) {
    BuiltinError e = assertThrows(BuiltinError.class, () -> toNumber(text));
    assertEquals("eval_builtin_error: invalid number: number too big", e.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"1e-99999999999999999999"})
  void rejectsAnExponentThatIsNotAnInt64(String text) {
    BuiltinError e = assertThrows(BuiltinError.class, () -> toNumber(text));
    assertEquals("eval_builtin_error: invalid number: invalid float", e.getMessage());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1e3", "1.5e-10", "1e-400", "1e-30103", "5.1e-30104", "-5.1e-30104", "0.0006e-30100",
        "0e-1000001", "0.0e999999999", "0x1ep4"
      })
  void keepsTheTextOfAnExponentInRange(String text) {
    assertEquals(text, ((RegoNumber) toNumber(text)).getSourceText());
  }

  private static RegoValue toNumber(String text) {
    RegoValue[] args = {new RegoString(text)};
    return REGISTRY.getBuiltIn("to_number").apply(new EvaluationContext.Builder().build(), args);
  }
}
