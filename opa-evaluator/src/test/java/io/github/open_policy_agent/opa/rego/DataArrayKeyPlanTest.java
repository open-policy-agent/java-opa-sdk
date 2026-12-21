package io.github.open_policy_agent.opa.rego;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoString;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * A string key into an array read straight from data selects the element when it is a number written like {@code "1"}, {@code "01"} or
 * {@code "1.0"}, as in OPA's storage lookup. An array copied to a variable does not. Expected values come from {@code opa eval} (OPA 1.23.3)
 * on data-array-key.rego with data {@code {"arr": [10, 20, 30], "nested": [{"2": "x"}, [5, 6]], "obj": {}, "m": {"2": "x"}, "mm": {"a": [[1, 2]]}}}; an empty expectation means undefined.
 */
class DataArrayKeyPlanTest {

  private static final ObjectMapper MAPPER = JsonMapper.builder().build();

  private static Engine engine;

  @BeforeAll
  static void loadPolicyAndData() throws IOException {
    final PolicyReader reader = ServiceLoader.load(PolicyReader.class).findFirst().orElseThrow();
    final Policy policy =
        reader.read(
            Objects.requireNonNull(DataArrayKeyPlanTest.class.getClassLoader().getResourceAsStream("engine/testdata/data-array-key-plan.json")));
    final RegoObject element = new RegoObject(Map.of(new RegoString("2"), new RegoString("x")));
    final RegoObject data =
        new RegoObject(
            Map.of(
                new RegoString("arr"),
                new RegoArray(List.of(RegoInt32.of(10), RegoInt32.of(20), RegoInt32.of(30))),
                new RegoString("nested"),
                new RegoArray(List.of(element, new RegoArray(List.of(RegoInt32.of(5), RegoInt32.of(6))))),
                new RegoString("obj"),
                new RegoObject(),
                new RegoString("m"),
                new RegoObject(Map.of(new RegoString("2"), new RegoString("x"))),
                new RegoString("mm"),
                new RegoObject(Map.of(new RegoString("a"), new RegoArray(List.of(new RegoArray(List.of(RegoInt32.of(1), RegoInt32.of(2)))))))));
    final Store store = new InMem();
    store.write("dak/all", new Bundle.Builder().withIrPolicy(policy).build(), data);
    engine = new Engine.Builder().withStore(store).build();
  }

  private static void assertResult(String rule, String key, String expected) throws IOException {
    assertInputResult(rule, "{\"k\":" + key + "}", expected);
  }

  private static void assertInputResult(String rule, String json, String expected) throws IOException {
    final Object input = MAPPER.readValue(json, Object.class);

    final List<Object> results = engine.prepareForEvaluation().withEntrypoint("dak/" + rule).build().eval(input);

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
        "\"0\"|10|5",
        "\"1\"|20|6",
        "\"01\"|20|6",
        "\"+1\"|20|6",
        "\"-0\"|10|5",
        "\"1.0\"|20|6",
        "\"1.\"|20|6",
        "\"00\"|10|5",
        "\".\"|10|5",
        "\".0\"|10|5",
        "\"+.\"|10|5",
        "\"-.\"|10|5",
        "\"-0.0\"|10|5",
        "\"0000000000000000001\"|20|6",
        "\"00000000000000000001\"||",
        "\"1.000000000000000000\"||",
        "\"1..0\"||",
        "\" 1\"||",
        "\"1e0\"||",
        "\"-1\"||",
        "\"3\"||",
        "\"a\"||",
        "\"\"||",
        "\"99999999999999999999\"||",
        "\"0x1\"||",
        "\"1.5\"||",
        "\"٣\"||",
        "1|20|6"
      })
  void aKeyReadStraightFromDataMatchesOpa(String key, String direct, String nested) throws IOException {
    assertResult("direct", key, direct);
    assertResult("nested", key, nested);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {"\"0\"|", "\"1\"|", "\"01\"|", "\"1.0\"|", "\"a\"|", "0|10", "1|20"})
  void anArrayCopiedToAVariableOnlyTakesNumbers(String key, String expected) throws IOException {
    assertResult("through_variable", key, expected);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', value = {"\"1\"||20", "\"a\"||", "1|8|20"})
  void aStringKeyIsNotCoercedOnceThePathIsOverriddenWith(String key, String overridden, String otherPathOverridden) throws IOException {
    assertResult("overridden", key, overridden);
    assertResult("other_path_overridden", key, otherPathOverridden);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', value = {"2|\"x\"|", "\"2\"|\"x\"|\"y\""})
  void aNumberKeyIsNotCoercedIntoAnObjectOnceThePathIsOverriddenWith(String key, String direct, String overridden) throws IOException {
    assertResult("object_direct", key, direct);
    assertResult("object_overridden", key, overridden);
  }

  @Test
  void dataUsedAsAWithValueStillCountsAsDataWhereItIsReadFromData() throws IOException {
    final String input = "{\"k\":2,\"s\":\"1\"}";

    assertInputResult("object_with_input_value", input, "\"x\"");
    assertInputResult("array_with_input_value", input, "20");
    assertInputResult("array_with_alias", input, "20");
    assertInputResult("array_with_alias_twice", input, "20");
  }

  @Test
  void aValueSuppliedByWithIsNotDataWhereItIsRead() throws IOException {
    final String input = "{\"k\":2,\"s\":\"1\"}";

    assertInputResult("nested_in_with_value", input, null);
    assertInputResult("alias_read_back", input, null);
  }

  @Test
  void aKeyIsCoercedOnAnArrayReachedByScanningData() throws IOException {
    assertInputResult("scanned", "{\"k\":\"1\"}", "[6]");
  }

  @Test
  void aValueFromWithIsNotDataOnALaterPassOfTheSameStatement() throws IOException {
    assertInputResult("reread_after_with", "{\"k\":\"1\"}", "[2]");
  }
}
