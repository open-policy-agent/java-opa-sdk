package io.github.open_policy_agent.opa.ast.builtin;

import io.github.open_policy_agent.opa.metrics.NoOpMetrics;
import io.github.open_policy_agent.opa.metrics.SimpleMetrics;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;

public class BuiltinContextTest {

    @Test
    void defaultsToNoOpMetrics() {
        BuiltinContext context = new BuiltinContext();

        assertSame(NoOpMetrics.instance(), context.getMetrics());
    }

    @Test
    void preservesProvidedMetrics() {
        SimpleMetrics metrics = new SimpleMetrics();
        BuiltinContext context = new BuiltinContext(metrics);

        assertSame(metrics, context.getMetrics());
    }

    @Test
    void copyConstructorPreservesMetrics() {
        SimpleMetrics metrics = new SimpleMetrics();

        EvaluationContext original = new EvaluationContext.Builder()
                .withMetrics(metrics)
                .build();

        EvaluationContext copy = new EvaluationContext(original);

        assertSame(metrics, copy.getBuiltinContext().getMetrics());
    }
}