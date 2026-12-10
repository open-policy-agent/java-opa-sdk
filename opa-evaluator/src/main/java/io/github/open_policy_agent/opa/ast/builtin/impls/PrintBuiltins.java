package io.github.open_policy_agent.opa.ast.builtin.impls;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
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
import io.github.open_policy_agent.opa.ir.EvalInternalError;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.PrintHook;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Implements the OPA {@code internal.print} builtin.
 *
 * <p>The OPA compiler rewrites {@code print(a, b, c)} into
 * {@code internal.print([{v | v = a}, {v | v = b}, {v | v = c}])}.
 * Each argument is wrapped in a set comprehension so that undefined values produce
 * an empty set rather than short-circuiting evaluation.
 *
 * <p>This implementation matches the Go OPA behavior in {@code topdown/print.go}:
 * <ul>
 *   <li>Empty set operand renders as {@code "<undefined>"}
 *   <li>String values are printed without quotes
 *   <li>All other values render as Rego source text
 *   <li>Multiple values in a set produce a cross-product of output lines
 *   <li>If no {@link PrintHook} is configured, print is a silent no-op
 *   <li>An operand that is neither a set nor a primitive halts evaluation with an internal error
 * </ul>
 */
public class PrintBuiltins {

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    PrintBuiltins instance = new PrintBuiltins();
    return Map.of("internal.print", instance::internalPrint);
  }

  @OpaBuiltin(
      name = "internal.print",
      description = "Print the operands. Used internally by the compiler when it rewrites print() calls.",
      args = {
        @OpaType(
            type = "array",
            name = "operands",
            description = "Array of set operands from compiler rewrite",
            dynamic = @OpaDynamic(type = "any"))
      },
      result = @OpaType(type = "boolean", description = "Always true"))
  public RegoValue internalPrint(EvaluationContext ctx, RegoValue[] args) {
    PrintHook hook = ctx.getPrintHook();
    if (hook == null) {
      // No hook configured — silently succeed, matching Go OPA behavior
      return RegoBoolean.TRUE;
    }

    if (args == null || args.length == 0) {
      return RegoBoolean.TRUE;
    }

    RegoArray operands;
    if (args[0] instanceof RegoArray) {
      operands = (RegoArray) args[0];
    } else {
      return RegoBoolean.TRUE;
    }

    List<RegoValue> sets = operands.getValue();
    if (sets.isEmpty()) {
      return RegoBoolean.TRUE;
    }

    // Build formatted operand lists for cross-product
    List<List<String>> formattedOperands = new ArrayList<>(sets.size());
    for (RegoValue operand : sets) {
      formattedOperands.add(formatOperand(operand));
    }

    // Generate cross-product of all operand values and print each combination
    crossProduct(formattedOperands, 0, new String[sets.size()], hook, ctx.isStrictBuiltinErrors());

    return RegoBoolean.TRUE;
  }

  /**
   * Formats one compiler-emitted part as every string it can render to, matching Go OPA's
   * {@code builtinPrintCrossProductOperands}: a primitive renders as itself, a set as each of its
   * values, and an empty set as {@code <undefined>}. Shared with {@code internal.template_string}.
   *
   * @throws EvalInternalError for any other part type
   */
  static List<String> formatOperand(RegoValue operand) {
    if (operand instanceof RegoString || operand instanceof RegoNumber || operand instanceof RegoBoolean || operand instanceof RegoNull) {
      return List.of(formatValue(operand));
    }
    if (!(operand instanceof RegoSet)) {
      throw new EvalInternalError("illegal argument type: " + operand.getTypeName());
    }
    final Set<RegoValue> values = ((RegoSet) operand).getValue();
    if (values.isEmpty()) {
      return List.of("<undefined>");
    }
    final List<String> formatted = new ArrayList<>(values.size());
    for (RegoValue val : values) {
      formatted.add(formatValue(val));
    }
    return formatted;
  }

  /** Strings render without quotes; everything else as Rego source text, like Go's {@code ast.Value.String()}. */
  private static String formatValue(RegoValue value) {
    if (value instanceof RegoString) {
      return ((RegoString) value).getValue();
    }
    return RegoValueFormatter.format(value);
  }

  /**
   * Generate cross-product of formatted operand values and call the print hook for each combination.
   * Matches Go OPA behavior where sets with multiple values produce one line per combination.
   * In strict builtin errors mode, hook exceptions propagate as BuiltinError.
   */
  private void crossProduct(
      List<List<String>> operands, int depth, String[] current,
      PrintHook hook, boolean strict) {
    if (depth == operands.size()) {
      try {
        hook.print(String.join(" ", current));
      } catch (Exception e) {
        if (strict) {
          throw new BuiltinError(e.getMessage());
        }
        // Non-strict: swallow, matching Go OPA behavior
      }
      return;
    }
    for (String val : operands.get(depth)) {
      current[depth] = val;
      crossProduct(operands, depth + 1, current, hook, strict);
    }
  }
}
