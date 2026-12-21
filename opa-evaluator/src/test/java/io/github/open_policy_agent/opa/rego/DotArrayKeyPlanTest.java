package io.github.open_policy_agent.opa.rego;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.Bundle;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code input.arr[input.k]} and {@code input.arr[to_number(input.s)]} on {@code [10, 20, [1]]}. Expected values come from {@code opa eval}
 * (OPA 1.23.3, also with {@code --strict-builtin-errors}) on dot-array.rego. OPA treats a key written with an exponent ({@code 1e0}) as
 * undefined. The SDK does too when the number keeps its text, as {@code to_number} does, but plain JSON input loses the text, so there
 * {@code 1e0} arrives as the number 1 and finds the element.
 */
class DotArrayKeyPlanTest {

  private static final ObjectMapper MAPPER = JsonMapper.builder().build();

  private static Engine engine;

  @BeforeAll
  static void loadPolicy() throws IOException {
    final PolicyReader reader = ServiceLoader.load(PolicyReader.class).findFirst().orElseThrow();
    final Policy policy =
        reader.read(
            Objects.requireNonNull(DotArrayKeyPlanTest.class.getClassLoader().getResourceAsStream("engine/testdata/dot-array-plan.json")));
    final Store store = new InMem();
    store.write("da/all", new Bundle.Builder().withIrPolicy(policy).build(), new RegoObject());
    engine = new Engine.Builder().withStore(store).build();
  }

  private static void assertResult(String rule, String json, String expected) throws IOException {
    final Object input = MAPPER.readValue(json, Object.class);

    final List<Object> results = engine.prepareForEvaluation().withEntrypoint("dotarr/" + rule).build().eval(input);

    if (expected == null) {
      assertEquals(0, results.size());
    } else {
      assertEquals(expected, MAPPER.writeValueAsString(((Map<?, ?>) results.get(0)).get("result")));
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "0|10",
        "1|20",
        "2|[1]",
        "1.0|20",
        "0.0|10",
        "-0|10",
        "1e0|20",
        "10e-1|20",
        "1.5|",
        "-1|",
        "4294967296|",
        "2147483648|",
        "9223372036854775807|",
        "18446744073709551616|",
        "null|",
        "true|",
        "\"a\"|",
        "[1]|",
        "[]|",
        "{}|"
      })
  void keyMatchesOpa(String key, String expected) throws IOException {
    assertResult("element", "{\"arr\":[10,20,[1]],\"k\":" + key + "}", expected);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "1e0|",
        "1E0|",
        "1.0e0|",
        "0.1e1|",
        "10e-1|",
        "1.000000000000000000|",
        "1.00000000000000000001|",
        "1|20",
        "1.0|20",
        "1.00|20",
        "-0|10",
        "-0.0|10",
        "0.0|10",
        "+1|20",
        "01|20"
      })
  void numberTextMatchesOpa(String text, String expected) throws IOException {
    assertResult("from_text", "{\"arr\":[10,20,[1]],\"s\":\"" + text + "\"}", expected);
  }
}
