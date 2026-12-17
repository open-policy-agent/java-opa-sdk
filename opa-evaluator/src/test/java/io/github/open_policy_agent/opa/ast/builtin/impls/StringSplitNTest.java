package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinRegistry;
import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ast.types.TypeUtils;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Cases the upstream fixtures leave out. Expected values are what {@code opa eval} (OPA 1.23.0)
 * prints for the same call. {@code n} is parsed from its text as a plan's number constant is.
 */
class StringSplitNTest {

  private static final BuiltinRegistry REGISTRY = BuiltinRegistry.allCapabilities();

  static Stream<Arguments> cases() {
    return Stream.of(
        Arguments.of("a,b,", ",", "3", List.of("a", "b", "")),
        Arguments.of(",a", ",", "-2", List.of("", "a")),
        // Split left to right, as Go does, even when taking parts from the right
        Arguments.of("aaa", "aa", "-1", List.of("a")),
        Arguments.of("aaa", "aa", "1", List.of("")),
        Arguments.of("a\ud83d\ude00b", "", "2", List.of("a", "\ud83d\ude00")),
        Arguments.of("a\ud83d\ude00b", "", "-1", List.of("b")),
        Arguments.of("", "", "2", List.of()),
        Arguments.of("", "", "-2", List.of()),
        Arguments.of("a.b.c", ".", "2.0", List.of("a", "b")),
        Arguments.of("a.b.c", ".", "-2.00000000000000000", List.of("b", "c")),
        Arguments.of("a.b.c", ".", "4294967296", List.of("a", "b", "c")),
        Arguments.of("a.b.c", ".", "-4294967296", List.of("a", "b", "c")),
        Arguments.of("a.b.c", ".", "9223372036854775807", List.of("a", "b", "c")),
        Arguments.of("a.b.c", ".", "-9223372036854775808", List.of("a", "b", "c")));
  }

  @ParameterizedTest(name = "strings.split_n({0}, {1}, {2})")
  @MethodSource("cases")
  void matchesOpa(String x, String delimiter, String n, List<String> expected) {
    assertEquals(expected, strings(splitN(x, delimiter, n)));
  }

  @ParameterizedTest(name = "strings.split_n(\"a.b.c\", \".\", {0})")
  @ValueSource(strings = {"1.5", "1e2", "9223372036854775808", "2.000000000000000000"})
  void rejectsWhatGoDoesNotReadAsInt64(String n) {
    TypeError e = assertThrows(TypeError.class, () -> splitN("a.b.c", ".", n));
    assertEquals("eval_type_error: operand 3 must be integer number but got floating-point number", e.getMessage());
  }

  private static RegoValue splitN(String x, String delimiter, String n) {
    RegoValue[] args = {new RegoString(x), new RegoString(delimiter), TypeUtils.parseStringToNumber(n)};
    return REGISTRY.getBuiltIn("strings.split_n").apply(new EvaluationContext.Builder().build(), args);
  }

  private static List<String> strings(RegoValue array) {
    List<String> out = new ArrayList<>();
    for (RegoValue part : ((RegoArray) array).getValues()) {
      out.add(((RegoString) part).getValue());
    }
    return out;
  }
}
