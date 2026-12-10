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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import tools.jackson.databind.JsonNode;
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
    Map<String, Object> doc = generateData(resources);
    data = json.writeValueAsBytes(doc);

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
    checkDecision(Fixtures.decision(preparedQuery.eval(input)), expectedDecision(doc, input));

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
   * Fail the run unless the SDK's decision equals the expected one. The decision is a set of counts,
   * so it is defined even when the data is missing or a rule evaluates wrongly; without this check
   * a wrong answer would be timed. Both sides are compared as parsed JSON text, so it doesn't matter
   * which Java number types they hold.
   */
  private void checkDecision(Object decision, Object expected) {
    if (!asJson(decision).equals(asJson(expected))) {
      throw new IllegalStateException(
          "inventory/decision for " + resources + " resources is " + decision + ", expected " + expected);
    }
  }

  private JsonNode asJson(Object value) {
    return json.readTree(json.writeValueAsString(value));
  }

  /**
   * Compute the decision {@code inventory.rego} gives for {@code doc} and {@code input} by applying
   * each of its rules directly, so the expectation holds at any size rather than only the default
   * ones. At 100, 1,000, and 10,000 resources it matches {@code opa eval} on the same data.
   */
  @SuppressWarnings("unchecked")
  static Map<String, Object> expectedDecision(Map<String, Object> doc, Object input) {
    List<Object> inputTeams = (List<Object>) ((Map<String, Object>) input).get("teams");
    Map<String, Map<String, Object>> teams = (Map<String, Map<String, Object>>) doc.get("teams");
    Set<Object> visible = new HashSet<>();
    Set<Object> violations = new HashSet<>();
    Set<Object> unowned = new HashSet<>();
    Map<String, Integer> byRegion = new HashMap<>();
    for (Object item : (List<Object>) doc.get("resources")) {
      Map<String, Object> r = (Map<String, Object>) item;
      Object id = r.get("id");
      String region = (String) r.get("region");
      if (inputTeams.contains(r.get("team"))) {
        visible.add(id);
      }
      if (!((Map<String, Object>) r.get("tags")).containsKey("cost_center")) {
        violations.add(id + ": missing cost_center tag");
      }
      if (Boolean.TRUE.equals(r.get("public")) && region.startsWith("eu-")) {
        violations.add(id + ": public resource in " + region);
      }
      if (!teams.get((String) r.get("team")).containsKey("oncall")) {
        unowned.add(id);
      }
      byRegion.merge(region, 1, Integer::sum);
    }
    return Map.of(
        "visible", visible.size(),
        "violations", violations.size(),
        "unowned", unowned.size(),
        "by_region", byRegion);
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
