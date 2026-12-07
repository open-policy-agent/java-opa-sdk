package io.github.open_policy_agent.opa.rego;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.Bundle;
import io.github.open_policy_agent.opa.ir.PolicyReader;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.jackson.RegoValueModule;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Evaluates {@code not} over references into data whose parent object exists but lacks the final
 * key ({@code engine/testdata/negated-data-lookup.rego}). The expected output is what {@code opa
 * eval} (OPA 1.23.0) prints for the same policy, data, and input (data.negation.result).
 */
class NegatedDataLookupTest {

  private static final String ENTRYPOINT = "negation/result";
  private static final JsonMapper MAPPER = JsonMapper.builder().addModule(new RegoValueModule()).build();
  private static final String DATA =
      "{\"teams\":{\"t0\":{},\"t1\":{\"oncall\":\"x\"}},"
          + "\"resources\":[{\"id\":\"r0\",\"team\":\"t0\"},{\"id\":\"r1\",\"team\":\"t1\"}]}";
  private static final String EXPECTED =
      "[{\"result\":{\"input_key\":true,\"literal_key\":true,\"local_key\":true,"
          + "\"present_key\":false,\"unowned\":[\"r0\"],\"with_missing\":false}}]";

  private static Policy policy;

  @BeforeAll
  static void loadPolicy() throws IOException {
    final PolicyReader reader = ServiceLoader.load(PolicyReader.class).findFirst().orElseThrow();
    policy =
        reader.read(
            Objects.requireNonNull(
                NegatedDataLookupTest.class
                    .getClassLoader()
                    .getResourceAsStream("engine/testdata/negated-data-lookup-plan.json")));
  }

  @Test
  void notOverAMissingKeyUnderDataMatchesOpa() throws IOException {
    final Store store = new InMem();
    store.write(
        ENTRYPOINT, new Bundle.Builder().withIrPolicy(policy).build(), MAPPER.readValue(DATA, RegoObject.class));
    final Engine.PreparedQuery query =
        new Engine.Builder().withStore(store).withEntrypoint(ENTRYPOINT).build().prepareForEvaluation().build();

    assertEquals(MAPPER.readTree(EXPECTED), MAPPER.valueToTree(query.eval(Map.of("team", "t0"))));
  }
}
