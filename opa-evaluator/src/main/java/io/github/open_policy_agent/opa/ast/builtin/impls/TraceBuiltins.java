package io.github.open_policy_agent.opa.ast.builtin.impls;

import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Implements the OPA {@code trace} builtin.
 *
 * <p>Matches Go OPA's {@code topdown.trace}: the argument must be a string, the call emits a
 * {@code Note} event carrying the message at the current source location when tracing is enabled,
 * and the result is always {@code true}. Without a configured tracer the call is a silent no-op
 * that still returns {@code true}.
 */
public class TraceBuiltins {

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    TraceBuiltins instance = new TraceBuiltins();
    return Map.of("trace", instance::trace);
  }

  @OpaBuiltin(
      name = "trace",
      description = "Emits a note event with the given message when tracing is enabled.",
      categories = {"tracing"},
      args = {
        @OpaType(type = "string", name = "note", description = "the note to include")
      },
      result = @OpaType(type = "boolean", name = "result", description = "always true"))
  public RegoValue trace(EvaluationContext ctx, RegoValue[] args) {
    RegoString note = ArgHelper.getArg(args, 0, RegoString.class);
    ctx.traceNote(note.getValue());
    return RegoBoolean.TRUE;
  }
}
