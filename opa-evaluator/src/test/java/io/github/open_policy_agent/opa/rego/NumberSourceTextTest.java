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

/**
 * OPA keeps the text a number was written with (1.0, 1e3, 2.50) in json.marshal, to_number, template strings and values nested in sprintf, and drops it in
 * arithmetic, yaml.marshal and a top-level sprintf argument. Expected values come from {@code opa eval} (OPA 1.23.0), run on the
 * policy in number-text.rego.
 */
class NumberSourceTextTest {

  private static Policy policy;

  @BeforeAll
  static void loadPolicy() throws IOException {
    final PolicyReader reader = ServiceLoader.load(PolicyReader.class).findFirst().orElseThrow();
    policy =
        reader.read(
            Objects.requireNonNull(
                NumberSourceTextTest.class.getClassLoader().getResourceAsStream("engine/testdata/number-text-plan.json")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "lits|[1.0,1e3,2.50,0.10,100,0.0005,1700000000.123,1E+2,-0.0]",
        "converted|[1.0,1e3,2.50]",
        "kept|{\"a\":1.0,\"b\":[2.50],\"c\":[1.0,2.50]}",
        "nested|[1.0, 2.50]",
        "top_level|1 2.5",
        "computed|[1,2.5,1.0]",
        "as_yaml|- 1\\n- 2.5\\n",
        "templated|1.0 1e3 2.50 0.0005 1 [1.0, 2.50] {1.0}",
        "rounded|[1,1,1,2,1,1000]",
        "sci|1.0E-5 1.5E300 0.0005 1e-7",
        "sci_json|[1.0E-5,1.5E300]",
        "written|+1.0 1. 0x1p4 +2.50"
      })
  void numberTextMatchesOpa(String rule, String expected) throws IOException {
    final Store store = new InMem();
    store.write("nt/all", new Bundle.Builder().withIrPolicy(policy).build(), new RegoObject());
    final Engine engine = new Engine.Builder().withStore(store).withEntrypoint("nt/" + rule).build();

    final List<Object> results = engine.prepareForEvaluation().withEntrypoint("nt/" + rule).build().eval(Map.of());

    assertEquals(expected.replace("\\n", "\n"), ((Map<?, ?>) results.get(0)).get("result"));
  }
}
