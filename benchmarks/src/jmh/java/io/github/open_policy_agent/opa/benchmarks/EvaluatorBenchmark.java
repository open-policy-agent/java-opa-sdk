package io.github.open_policy_agent.opa.benchmarks;

import io.github.open_policy_agent.opa.bundle.FileSystemBundleLoader;
import io.github.open_policy_agent.opa.rego.Engine;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

import tools.jackson.databind.json.JsonMapper;

/**
 * Measures the evaluator hot path end to end on the {@code rbac} fixture: loading a compiled bundle,
 * preparing a query plan, and evaluating a warmed query.
 *
 * <p>The stages are separate benchmarks so a regression can be attributed to the phase that caused
 * it (parsing the plan vs. warming it vs. evaluating it).
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class EvaluatorBenchmark {

  private static final String FIXTURE = "rbac";
  private static final String ENTRYPOINT = "rbac/allow";

  private Path bundleDir;
  private Object input;

  /** Engine with the bundle already loaded, used by the plan-prepare and eval benchmarks. */
  private Engine engine;

  /** A warmed query, used by the eval benchmark. */
  private Engine.PreparedQuery preparedQuery;

  @Setup
  public void setup() throws Exception {
    bundleDir = Fixtures.extractBundle(FIXTURE, "plan.json", "data.json", ".manifest", "rbac.rego");
    input = JsonMapper.builder().build().readValue(Fixtures.read(FIXTURE, "input.json"), Object.class);

    engine = buildEngine();
    preparedQuery = engine.prepareForEvaluation().withEntrypoint(ENTRYPOINT).build();

    // The input is allowed through a role grant. Check that, so a bundle that loads without its data
    // (or an evaluator regression) fails the run instead of timing the default-false path.
    Object decision = Fixtures.decision(preparedQuery.eval(input));
    if (!Boolean.TRUE.equals(decision)) {
      throw new IllegalStateException("rbac/allow should be true for the fixture input, got: " + decision);
    }
  }

  private Engine buildEngine() {
    Store store = new InMem();
    return new Engine.Builder()
        .withStore(store)
        .withBundleLoader(new FileSystemBundleLoader(FIXTURE, bundleDir))
        .withEntrypoint(ENTRYPOINT)
        .build();
  }

  /**
   * Bundle load: read the bundle directory and parse the compiled {@code plan.json} and
   * {@code data.json} into a fresh store. This is the cost paid once per bundle activation.
   */
  @Benchmark
  public void bundleLoad(Blackhole bh) {
    Store store = new InMem();
    bh.consume(new FileSystemBundleLoader(FIXTURE, bundleDir).load(store));
    bh.consume(store);
  }

  /**
   * Plan prepare: warm a {@link Engine.PreparedQuery} from an already-built engine. This
   * pre-computes plan data so later evaluations avoid repeated setup.
   */
  @Benchmark
  public void planPrepare(Blackhole bh) {
    bh.consume(engine.prepareForEvaluation().withEntrypoint(ENTRYPOINT).build());
  }

  /** Average time to evaluate the warmed prepared query. */
  @Benchmark
  public List<Object> eval() {
    return preparedQuery.eval(input);
  }
}
