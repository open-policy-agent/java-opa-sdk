package io.github.open_policy_agent.opa.benchmarks;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.BundleParser;
import io.github.open_policy_agent.opa.bundle.FileSystemBundleLoader;
import io.github.open_policy_agent.opa.rego.Engine;
import io.github.open_policy_agent.opa.spi.Services;
import io.github.open_policy_agent.opa.storage.InMem;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import tools.jackson.databind.json.JsonMapper;

/**
 * Measures how evaluation and data parsing scale with the size of {@code data}, using the {@code
 * inventory} fixture. The rbac fixture in {@link EvaluatorBenchmark} is small enough that it mostly
 * measures per-evaluation overhead; this one iterates over every resource several times, builds sets
 * and objects, and calls string builtins, so costs that grow with data show up here.
 *
 * <p>The data document is generated at the size under test rather than checked in, so the fixture
 * directory only holds the policy and its compiled plan.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class InventoryBenchmark {

  private static final String FIXTURE = "inventory";
  private static final String ENTRYPOINT = "inventory/decision";

  private static final String[] REGIONS = {
    "eu-west-1", "eu-central-1", "us-east-1", "us-west-2", "ap-south-1", "ap-northeast-1"
  };
  private static final int TEAMS = 50;

  /** Number of entries in {@code data.resources}. */
  @Param({"100", "1000", "10000"})
  public int resources;

  private final JsonMapper json = JsonMapper.builder().build();

  /** The generated data document, encoded as the {@code data.json} a bundle would carry. */
  private byte[] data;

  private BundleParser parser;
  private Engine.PreparedQuery preparedQuery;
  private Object input;

  @Setup
  public void setup() throws IOException {
    data = json.writeValueAsBytes(generateData(resources));

    Path bundleDir = Fixtures.extractBundle(FIXTURE, "plan.json", ".manifest", "inventory.rego");
    Path dataFile = bundleDir.resolve("data.json");
    Files.write(dataFile, data);
    dataFile.toFile().deleteOnExit();

    Engine engine =
        new Engine.Builder()
            .withStore(new InMem())
            .withBundleLoader(new FileSystemBundleLoader(FIXTURE, bundleDir))
            .withEntrypoint(ENTRYPOINT)
            .build();
    preparedQuery = engine.prepareForEvaluation().withEntrypoint(ENTRYPOINT).build();
    input = json.readValue(Fixtures.read(FIXTURE, "input.json"), Object.class);
    checkDecision(Fixtures.decision(preparedQuery.eval(input)));

    parser =
        Services.loadAtMostOne(BundleParser.class)
            .orElseThrow(() -> new IllegalStateException("No BundleParser on the classpath"));
  }

  /** Evaluate the decision against data of the size under test. */
  @Benchmark
  public List<Object> eval() {
    return preparedQuery.eval(input);
  }

  /** Parse {@code data.json} of the size under test through the active {@link BundleParser}. */
  @Benchmark
  public RegoObject parseData() throws IOException {
    return parser.parseData(new ByteArrayInputStream(data));
  }

  /**
   * Fail the run if the decision shows the data was not loaded or not iterated. The decision is a
   * set of counts, so it is defined even with no data at all; without this check a broken load would
   * time a near no-op at every size.
   */
  private void checkDecision(Object decision) {
    if (!(decision instanceof Map<?, ?> counts) || !(counts.get("by_region") instanceof Map<?, ?> byRegion)) {
      throw new IllegalStateException("Unexpected inventory/decision: " + decision);
    }
    long regionTotal = 0;
    for (Object n : byRegion.values()) {
      regionTotal += ((Number) n).longValue();
    }
    if (regionTotal != resources
        || ((Number) counts.get("visible")).longValue() == 0
        || ((Number) counts.get("violations")).longValue() == 0) {
      throw new IllegalStateException(
          "inventory/decision does not reflect " + resources + " generated resources: " + decision);
    }
  }

  /**
   * Build the data document deterministically: {@code resources} entries spread across six regions
   * and fifty teams, with a tenth missing a {@code cost_center} tag, a seventh public, and a fifth of
   * the teams without an on-call contact, so every rule in the policy has work to do.
   */
  static Map<String, Object> generateData(int resources) {
    List<Object> items = new ArrayList<>(resources);
    for (int i = 0; i < resources; i++) {
      Map<String, Object> tags = new LinkedHashMap<>();
      tags.put("env", i % 3 == 0 ? "prod" : "dev");
      if (i % 10 != 0) {
        tags.put("cost_center", "cc-" + (i % 20));
      }
      Map<String, Object> resource = new LinkedHashMap<>();
      resource.put("id", String.format(Locale.ROOT, "res-%05d", i));
      resource.put("team", "team-" + (i % TEAMS));
      resource.put("region", REGIONS[i % REGIONS.length]);
      resource.put("public", i % 7 == 0);
      resource.put("tags", tags);
      items.add(resource);
    }

    Map<String, Object> teams = new LinkedHashMap<>();
    for (int t = 0; t < TEAMS; t++) {
      Map<String, Object> team = new LinkedHashMap<>();
      if (t % 5 != 0) {
        team.put("oncall", "oncall-" + t + "@example.com");
      }
      teams.put("team-" + t, team);
    }

    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("resources", items);
    doc.put("teams", teams);
    return doc;
  }
}
