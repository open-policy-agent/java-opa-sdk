package io.github.open_policy_agent.opa.ast.builtin;

import io.github.open_policy_agent.opa.metrics.Metrics;
import io.github.open_policy_agent.opa.metrics.NoOpMetrics;

public class BuiltinContext {
  // TODO: [ENTERPRISE] [MED] Add nd_builtin_cache (non-deterministic builtin cache) support for
  // time.now_ns(), opa.runtime(), etc. Also add metrics, tracers, and other evaluation context.
  private final Metrics metrics;

    public BuiltinContext(Metrics metrics) {
        this.metrics = metrics;
    }


    public BuiltinContext() {
        this(NoOpMetrics.instance());
    }

    public Metrics getMetrics() {
        return this.metrics;
    }



}
