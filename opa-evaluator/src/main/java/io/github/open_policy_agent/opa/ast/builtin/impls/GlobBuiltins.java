
package io.github.open_policy_agent.opa.ast.builtin.impls;
import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;

import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.Set;

import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.getArg;

public class GlobBuiltins {

    public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
        GlobBuiltins instance = new GlobBuiltins();

        return Map.of("glob.quote_meta", instance::quoteMeta);
    }

    private static final Set<Character> SPECIAL_CHARS =
            Set.of('*', '?', '\\', '[', ']', '{', '}');

    @OpaBuiltin(
            name = "glob.quote_meta",
            description = "Escapes all glob pattern metacharacters in the input string.",
            categories = {"glob"},
            args = {
                    @OpaType(
                            type = "string",
                            name = "pattern",
                            description = "Glob pattern")
            },
            result = @OpaType(
                    type = "string",
                    name = "output",
                    description = "The escaped glob pattern"))
    public RegoString quoteMeta(EvaluationContext ctx, RegoValue[] args) {
        RegoString pattern = getArg(args, 0, RegoString.class);
        String input = pattern.getValue();

        StringBuilder result = new StringBuilder();

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (SPECIAL_CHARS.contains(c)) {
                result.append('\\');
            }

            result.append(c);
        }

        return new RegoString(result.toString());
    }


}