package io.github.open_policy_agent.opa.ast.builtin.impls;

import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaDynamic;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.ast.builtin.impls.utils.RegoValueFormatter;
import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoNull;
import io.github.open_policy_agent.opa.ast.types.RegoNumber;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ir.EvalConflictError;
import io.github.open_policy_agent.opa.ir.EvalInternalError;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;

import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Implements the OPA {@code internal.template_string} builtin, the target of Rego string
 * interpolation ({@code $"hello {input.name}"}).
 *
 * <p>The compiler passes an array of parts: literal strings and primitives as-is, and every other
 * expression wrapped in a set comprehension so that an undefined value renders as
 * {@code <undefined>} rather than making the whole string undefined. Matches Go OPA
 * {@code topdown/template_string.go}.
 */
public class TemplateStringBuiltins {

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    return Map.of("internal.template_string", TemplateStringBuiltins::templateString);
  }

  @OpaBuiltin(
      name = "internal.template_string",
      description = "Render a template string. Used internally by the compiler when it rewrites string interpolation.",
      args = {
        @OpaType(
            type = "array",
            name = "parts",
            description = "Template parts from compiler rewrite",
            dynamic = @OpaDynamic(type = "any"))
      },
      result = @OpaType(type = "string", description = "The rendered string"))
  public static RegoValue templateString(EvaluationContext ctx, RegoValue[] args) {
    if (!(args[0] instanceof RegoArray)) {
      throw new TypeError("operand 1 must be array but got " + args[0].getTypeName());
    }

    final StringBuilder sb = new StringBuilder();
    boolean multipleOutputs = false;
    for (RegoValue part : ((RegoArray) args[0]).getValue()) {
      if (part instanceof RegoString || part instanceof RegoNumber || part instanceof RegoBoolean || part instanceof RegoNull) {
        sb.append(format(part));
      } else if (part instanceof RegoSet) {
        final Set<RegoValue> values = ((RegoSet) part).getValue();
        if (values.isEmpty()) {
          sb.append("<undefined>");
        } else {
          multipleOutputs |= values.size() > 1;
          sb.append(format(values.iterator().next()));
        }
      } else {
        throw new EvalInternalError("illegal argument type: " + part.getTypeName());
      }
    }

    if (multipleOutputs) {
      throw new EvalConflictError("template-strings must not produce multiple outputs");
    }
    return new RegoString(sb.toString());
  }

  private static String format(RegoValue value) {
    return value instanceof RegoString ? ((RegoString) value).getValue() : RegoValueFormatter.format(value);
  }
}
