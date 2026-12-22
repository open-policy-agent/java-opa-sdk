package io.github.open_policy_agent.opa.rego;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.Bundle;
import io.github.open_policy_agent.opa.ir.EvalConflictError;
import io.github.open_policy_agent.opa.ir.PolicyReader;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * A string never equals a number, whichever side it is on and whether the comparison is a scan or a lookup. Expected values come from
 * {@code opa eval} (OPA 1.23.3) on string-number-equality.rego.
 */
class StringNumberEqualityPlanTest {

  private static final ObjectMapper MAPPER = JsonMapper.builder().build();

  private static Engine engine;

  @BeforeAll
  static void loadPolicy() throws IOException {
    final PolicyReader reader = ServiceLoader.load(PolicyReader.class).findFirst().orElseThrow();
    final Policy policy =
        reader.read(
            Objects.requireNonNull(
                StringNumberEqualityPlanTest.class.getClassLoader().getResourceAsStream("engine/testdata/string-number-equality-plan.json")));
    final Store store = new InMem();
    store.write("sne/all", new Bundle.Builder().withIrPolicy(policy).build(), new RegoObject());
    engine = new Engine.Builder().withStore(store).build();
  }

  private static List<Object> evaluate(String rule, String string) throws IOException {
    final Object input =
        MAPPER.readValue(
            "{\"s\":" + MAPPER.writeValueAsString(string) + ",\"ni\":1,\"nb\":1099511627776,\"nd\":1.5,\"nums\":[1,1099511627776,1.5],\"strs\":[\"1\",\"2\"]}",
            Object.class);
    return engine.prepareForEvaluation().withEntrypoint("sne/" + rule).build().eval(input);
  }

  private static String result(String rule, String string) throws IOException {
    final List<Object> results = evaluate(rule, string);
    return results.isEmpty() ? "undefined" : MAPPER.writeValueAsString(((Map<?, ?>) results.get(0)).get("result"));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"1", "01", "1099511627776", "1.5", "1.0", "1e0", " 1", "abc", ""})
  void aStringNeverEqualsANumber(String string) {
    assertAll(
        () -> assertEquals("false", result("string_equals_number", string)),
        () -> assertEquals("false", result("number_equals_string", string)),
        () -> assertEquals("true", result("string_not_equals_number", string)),
        () -> assertEquals("true", result("number_not_equals_string", string)),
        () -> assertEquals("false", result("in_literal", string)),
        () -> assertEquals("false", result("in_inputs", string)),
        () -> assertEquals("false", result("number_in_array_of_input_string", string)),
        () -> assertEquals("[]", result("filter_number_first", string)),
        () -> assertEquals("[]", result("filter_string_first", string)),
        () -> assertEquals("undefined", result("set_lookup", string)),
        () -> assertEquals("undefined", result("object_lookup", string)));
  }

  @Test
  void aNumberNeverEqualsAStringInAnArray() throws IOException {
    assertEquals("false", result("number_in_strings", "1"));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"conflict_number_first", "conflict_string_first"})
  void aNumberAndAStringForTheSameObjectKeyConflict(String rule) {
    assertThrows(EvalConflictError.class, () -> evaluate(rule, "1"));
  }
}
