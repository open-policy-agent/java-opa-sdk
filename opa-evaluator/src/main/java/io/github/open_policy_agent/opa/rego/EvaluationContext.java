package io.github.open_policy_agent.opa.rego;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import io.github.open_policy_agent.opa.ast.builtin.BuiltinRegistry;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.cache.NdBuiltinCache;
import io.github.open_policy_agent.opa.ir.BlockEvent;
import io.github.open_policy_agent.opa.ir.Location;
import io.github.open_policy_agent.opa.ir.StatementEvent;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.stmts.Stmt;
import io.github.open_policy_agent.opa.metrics.Metrics;
import io.github.open_policy_agent.opa.metrics.NoOpMetrics;
import io.github.open_policy_agent.opa.profiling.NoOpStatementProfiler;
import io.github.open_policy_agent.opa.profiling.StatementProfiler;
import io.github.open_policy_agent.opa.storage.Store;
import io.github.open_policy_agent.opa.tracing.CoverageRecorder;
import io.github.open_policy_agent.opa.tracing.Event;
import io.github.open_policy_agent.opa.tracing.Operation;
import io.github.open_policy_agent.opa.tracing.Profiler;
import io.github.open_policy_agent.opa.tracing.QueryTracer;

public class EvaluationContext {
  private static final Logger LOGGER = new Logger.StandardLogger();

  public String entrypoint;
  public RegoValue input;
  public Store store;
  public BuiltinRegistry builtinRegistry;
  public final Metrics metrics;
  public final StatementProfiler statementProfiler;
  private final QueryTracer tracer;
  /** Source location of the statement currently being evaluated, used by the trace builtin. */
  private Location currentLocation;
  private final long evalStartTime = System.currentTimeMillis();
  private final List<Profiler> profilers;
  private final boolean ruleResultCache;
  private final boolean statementHooks;
  private final boolean strictBuiltinErrors;
  public final boolean sortSets;
  private final NdBuiltinCache ndBuiltinCache;
  private final PrintHook printHook;
  private final RegoValue runtime;

  /**
   * Tracks non-deterministic builtin cache values used during this evaluation. Format:
   * Map<builtinName, List<CacheCall>> where each CacheCall contains args and result.
   */
  private final Map<String, List<CacheCall>> ndCacheValues = new HashMap<>();

  public EvaluationContext(EvaluationContext other) {
    if (other == null) {
      throw new IllegalArgumentException("null EvaluationContext");
    }
    this.entrypoint = other.entrypoint;
    this.input = other.input;
    this.store = other.store;
    this.builtinRegistry = other.builtinRegistry;
    this.tracer = other.tracer;
    this.currentLocation = other.currentLocation;
    this.metrics = other.metrics;
    this.statementProfiler = other.statementProfiler;
    this.profilers = other.profilers;
    this.strictBuiltinErrors = other.strictBuiltinErrors;
    this.sortSets = other.sortSets;
    this.ndBuiltinCache = other.ndBuiltinCache;
    this.printHook = other.printHook;
    this.runtime = other.runtime;
    this.ruleResultCache = other.ruleResultCache;
    this.statementHooks = other.statementHooks;
  }

  private EvaluationContext(Builder builder) {
    this.entrypoint = builder.entrypoint;
    this.input = builder.input;
    this.store = builder.store;
    this.builtinRegistry = builder.builtinRegistry;
    this.tracer = builder.tracer;
    this.metrics = builder.metrics;
    this.statementProfiler = builder.statementProfiler;
    this.profilers = List.copyOf(builder.profilers);
    this.strictBuiltinErrors = builder.strictBuiltinErrors;
    this.sortSets = builder.sortSets;
    this.ndBuiltinCache = builder.ndBuiltinCache;
    this.printHook = builder.printHook;
    this.runtime = builder.runtime;
    this.statementHooks =
        tracer != null
            || !profilers.isEmpty()
            || statementProfiler.getClass() != NoOpStatementProfiler.class;
    this.ruleResultCache = builder.ruleResultCache && !statementHooks;
  }

  /**
   * Whether the evaluator may reuse the result of a rule within this evaluation. False when it was
   * turned off with {@link Builder#withoutRuleResultCache()}, or when a tracer, a profiler or a
   * statement profiler is attached, since a reused result would skip the events they expect.
   */
  protected boolean ruleResultCacheActive() {
    return ruleResultCache;
  }

  /**
   * Whether anything listens to individual statements: a tracer, a {@link Profiler} or a statement
   * profiler.
   */
  protected boolean hasStatementHooks() {
    return statementHooks;
  }

  public boolean isStrictBuiltinErrors() {
    return strictBuiltinErrors;
  }

  public long getEvalStartTime() {
    return evalStartTime;
  }

  /**
   * Get the non-deterministic builtin cache, if configured.
   *
   * @return The ND builtin cache, or null if not configured
   */
  public NdBuiltinCache getNdBuiltinCache() {
    return ndBuiltinCache;
  }

  public PrintHook getPrintHook() {
    return printHook;
  }

  /**
   * Runtime metadata returned by the {@code opa.runtime} builtin, if configured.
   *
   * @return the runtime value, or null when unset (builtin returns an empty object)
   */
  public RegoValue getRuntime() {
    return runtime;
  }

  public void traceEnterEvent(Stmt stmt, int blockIndex, int stmtIndex) {
    this.currentLocation = stmt.getLocation();
    if (this.tracer != null) {
      String stmtKind = stmt.getClass().getSimpleName();
      this.tracer.traceEvent(
          new StatementEvent(Operation.ENTER, stmt, stmtKind, stmt.getLocation(), blockIndex, stmtIndex));
    }

    for (Profiler p : this.profilers) {
      p.addStart();
    }
  }

  public void traceExitEvent(Stmt stmt, int blockIndex, int stmtIndex, long duration) {
    if (tracer != null) {
      String stmtKind = stmt.getClass().getSimpleName();
      this.tracer.traceEvent(
          new StatementEvent(Operation.EXIT, stmt, stmtKind, stmt.getLocation(), blockIndex, stmtIndex));
    }

    for (Profiler p : profilers) {
      p.addEntry(stmt.getLocation(), duration);
    }
  }

  public void traceEnterBlock() {
    if (tracer != null) {
      tracer.traceEvent(new BlockEvent(Operation.ENTER));
    }
  }

  public void traceExitBlock() {
    if (tracer != null) {
      tracer.traceEvent(new BlockEvent(Operation.EXIT));
    }
  }

  public void traceBreak() {
    if (tracer != null) {
      tracer.traceEvent(new Event(Operation.BREAK, null));
    }
  }

  /**
   * Emits a {@code Note} tracing event carrying {@code message} at the statement currently being
   * evaluated, matching Go OPA's {@code trace} builtin. No event is recorded without a tracer.
   */
  public void traceNote(String message) {
    if (tracer != null) {
      tracer.traceEvent(new Event(Operation.NOTE, currentLocation, message));
    }
  }

  /**
   * Record a non-deterministic builtin cache value used during this evaluation.
   *
   * @param builtinName Name of the builtin function
   * @param args Arguments passed to the builtin
   * @param result Result returned by the builtin
   */
  public void recordNdCacheValue(String builtinName, RegoValue[] args, RegoValue result) {
    ndCacheValues
        .computeIfAbsent(builtinName, k -> new ArrayList<>())
        .add(new CacheCall(args, result));
  }

  /**
   * Get all non-deterministic cache values used during this evaluation.
   *
   * @return Map of builtin name to list of cache calls (args + result)
   */
  public Map<String, List<CacheCall>> getNdCacheValues() {
    return Collections.unmodifiableMap(ndCacheValues);
  }

  /** Represents a single non-deterministic builtin cache call with arguments and result. */
  public static class CacheCall {
    private final RegoValue[] args;
    private final RegoValue result;

    public CacheCall(RegoValue[] args, RegoValue result) {
      this.args = args;
      this.result = result;
    }

    public RegoValue[] getArgs() {
      return args;
    }

    public RegoValue getResult() {
      return result;
    }
  }

  /**
   * The field is null until one is set or resolved: an {@link Engine} supplies its
   * own for a context without one, and a context used without an engine falls
   * back to all capabilities.
   */
  public BuiltinRegistry builtinRegistry() {
    if (builtinRegistry == null) {
      builtinRegistry = BuiltinRegistry.allCapabilities();
    }
    return builtinRegistry;
  }

  public static class Builder {
    private String entrypoint;
    private RegoValue input;
    private Store store;
    private BuiltinRegistry builtinRegistry;
    private QueryTracer tracer;
    Metrics metrics;
    StatementProfiler statementProfiler;
    final List<Profiler> profilers = new ArrayList<>();
    private boolean strictBuiltinErrors = false;
    private boolean ruleResultCache = true;
    private boolean sortSets = false;
    private NdBuiltinCache ndBuiltinCache;
    private PrintHook printHook = PrintHook.logger(new Logger.StandardLogger());
    private RegoValue runtime;

    public Builder withStrictBuiltinErrors() {
      this.strictBuiltinErrors = true;
      return this;
    }

    /**
     * Turns off the rule result cache, which is on by default. The cache runs the body of a rule
     * whose only parameters are input and data once per evaluation and reuses the result, so a rule
     * referenced from a loop is not evaluated again for every iteration. Undefined results are
     * reused too, and errors never are. It applies only to the evaluation's own input and data (not
     * to values set with {@code with}), and is bypassed when a tracer, profiler, coverage or
     * statement profiler is attached. Call this to make the evaluator run every rule body each time
     * it is referenced. This option may be deprecated if the OPA planner later emits this caching in
     * the plan itself.
     *
     * @return this builder
     */
    public Builder withoutRuleResultCache() {
      this.ruleResultCache = false;
      return this;
    }

    public Builder withEntrypoint(String entrypoint) {
      this.entrypoint = entrypoint;
      return this;
    }

    public Builder withInput(RegoValue input) {
      this.input = input;
      return this;
    }

    public Builder withSortedSets() {
      this.sortSets = true;
      return this;
    }

    public Builder withStore(Store store) {
      this.store = store;
      return this;
    }

    public Builder withBuiltinRegistry(BuiltinRegistry builtinRegistry) {
      this.builtinRegistry = builtinRegistry;
      return this;
    }

    public Builder withTracer(QueryTracer tracer) {
      this.tracer = tracer;
      return this;
    }

    public Builder withMetrics(Metrics metrics) {
      this.metrics = metrics;
      return this;
    }

    public Builder withStatementProfiler(StatementProfiler statementProfiler) {
      this.statementProfiler = statementProfiler;
      return this;
    }

    /**
     * Register a profiler. May be called multiple times to register more than one profiler; each
     * receives every {@code addStart} / {@code addEntry} callback during evaluation in
     * registration order.
     */
    public Builder withProfiler(Profiler profiler) {
      this.profilers.add(profiler);
      return this;
    }

    public Builder withNdBuiltinCache(NdBuiltinCache ndBuiltinCache) {
      this.ndBuiltinCache = ndBuiltinCache;
      return this;
    }

    public Builder withPrintHook(PrintHook printHook) {
      this.printHook = printHook;
      return this;
    }

    /**
     * Set the runtime object returned by {@code opa.runtime}. Typically includes {@code env},
     * {@code version}, {@code commit}, and optionally {@code config}.
     *
     * @param runtime runtime metadata, or null for an empty object
     * @return this builder
     */
    public Builder withRuntime(RegoValue runtime) {
      this.runtime = runtime;
      return this;
    }

    public String getEntrypoint() {
      return entrypoint;
    }

    public EvaluationContext build() {
      if (metrics == null) {
        metrics = NoOpMetrics.instance();
      }
      if (statementProfiler == null) {
        statementProfiler = new NoOpStatementProfiler();
      }
      installCoverageProfiler();
      return new EvaluationContext(this);
    }

    /**
     * Adds the JVM-wide coverage profiler when {@code -Dopa.coverage.output} is set.
     *
     * <p>Every evaluation passes through here. This is what lets coverage be collected from code
     * that never asked for it. Profilers are keyed by policy, so repeated evaluations in one JVM
     * accumulate into the same profiler.
     */
    private void installCoverageProfiler() {
      if (!CoverageRecorder.isEnabled() || store == null) {
        return;
      }

      try {
        // filter guards against re-adding the shared profiler if this builder is reused to
        // build() more than once, which would deliver every callback to it repeatedly.
        CoverageRecorder.profilerFor(policyForCoverage())
            .filter(profiler -> !this.profilers.contains(profiler))
            .ifPresent(this.profilers::add);
      } catch (RuntimeException e) {
        LOGGER.error("could not resolve policy for coverage: %s", e);
      }
    }

    /**
     * The policy for {@link #entrypoint}, or {@code null} when it does not resolve.
     *
     * <p>{@link Store#getIrPolicyForEntrypoint(String)} falls back to the first policy it finds
     * when no plan matches, so the plan itself is checked to tell "no policy for this entrypoint"
     * apart from "some other policy" — feeding coverage from the wrong policy back into a
     * profiler would resolve its ranges against the wrong file table.
     */
    private Policy policyForCoverage() {
      Policy policy = store.getIrPolicyForEntrypoint(entrypoint);
      if (policy == null
          || policy.getPlans() == null
          || policy.getPlans().getPlans() == null
          || policy.getPlans().getPlanByName(entrypoint) == null) {
        return null;
      }
      return policy;
    }
  }
}
