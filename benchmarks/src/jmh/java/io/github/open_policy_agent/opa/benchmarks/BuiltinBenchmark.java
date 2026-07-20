package io.github.open_policy_agent.opa.benchmarks;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinRegistry;
import io.github.open_policy_agent.opa.ast.builtin.impls.CryptoBuiltins;
import io.github.open_policy_agent.opa.ast.builtin.impls.RegexBuiltins;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;

import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/**
 * Measures the overhead of invoking builtin functions directly, bypassing full policy evaluation so
 * the numbers reflect the builtin implementation itself plus argument handling.
 *
 * <p>Three representative, side-effect-free (no network) builtins are covered: a hash
 * ({@code crypto.sha256}), a regex ({@code regex.match}), and a string builtin ({@code contains}).
 * The hash and regex functions are pulled straight from their {@code opa-builtins} provider classes;
 * {@code contains} is a core builtin resolved through the registry.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class BuiltinBenchmark {

  private EvaluationContext ctx;

  private BiFunction<EvaluationContext, RegoValue[], RegoValue> sha256;
  private BiFunction<EvaluationContext, RegoValue[], RegoValue> regexMatch;
  private BiFunction<EvaluationContext, RegoValue[], RegoValue> contains;

  private RegoValue[] hashArgs;
  private RegoValue[] regexArgs;
  private RegoValue[] containsArgs;

  @Setup
  public void setup() {
    BuiltinRegistry registry = BuiltinRegistry.allCapabilities();
    ctx = new EvaluationContext.Builder().withBuiltinRegistry(registry).build();

    sha256 = require(new CryptoBuiltins().builtins(), "crypto.sha256");
    regexMatch = require(new RegexBuiltins().builtins(), "regex.match");
    contains = require(registry.getBuiltIn("contains"), "contains");

    hashArgs = new RegoValue[] {new RegoString("the quick brown fox jumps over the lazy dog")};
    regexArgs =
        new RegoValue[] {new RegoString("[a-z]+@example\\.com"), new RegoString("alice@example.com")};
    containsArgs = new RegoValue[] {new RegoString("the quick brown fox"), new RegoString("brown")};
  }

  private static BiFunction<EvaluationContext, RegoValue[], RegoValue> require(
      java.util.Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins,
      String name) {
    return require(builtins.get(name), name);
  }

  private static BiFunction<EvaluationContext, RegoValue[], RegoValue> require(
      BiFunction<EvaluationContext, RegoValue[], RegoValue> fn, String name) {
    if (fn == null) {
      throw new IllegalStateException("Builtin not available on the classpath: " + name);
    }
    return fn;
  }

  /** Hash builtin overhead. */
  @Benchmark
  public RegoValue cryptoSha256() {
    return sha256.apply(ctx, hashArgs);
  }

  /** Regex builtin overhead (includes pattern compilation, as the SDK does not cache it). */
  @Benchmark
  public RegoValue regexMatch() {
    return regexMatch.apply(ctx, regexArgs);
  }

  /** String builtin overhead. */
  @Benchmark
  public RegoValue stringContains() {
    return contains.apply(ctx, containsArgs);
  }
}
