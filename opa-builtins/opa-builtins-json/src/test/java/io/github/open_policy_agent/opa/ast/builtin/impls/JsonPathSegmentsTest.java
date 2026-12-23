package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A number segment in an array-form path of json.filter or json.remove matches nothing, as in OPA.
 * Expected values come from {@code opa eval} (OPA 1.23.3), except where noted: for a path that matches nothing OPA's json.filter keeps the
 * containers on the way to it ({"a":[]} for ["a",1]), where this returns {}.
 */
class JsonPathSegmentsTest {

  private final JsonBuiltins builtins = new JsonBuiltins();
  private final EvaluationContext ctx = new EvaluationContext.Builder().build();

  private RegoValue json(String text) {
    return builtins.unmarshal(ctx, new RegoValue[] {new RegoString(text)});
  }

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          {"a":[10,20,30]} | [["a",1]]             | {}              | {"a":[10,20,30]}
          {"a":[10,20,30]} | [["a",1],["a","2"]]   | {"a":[30]}      | {"a":[10,20]}
          {"a":[10,20,30]} | [["a",true]]          | {}              | {"a":[10,20,30]}
          {"a":1,"b":2}    | [["a"],[1]]           | {"a":1}         | {"b":2}
          {"a":[10,20,30]} | [["a","1"]]           | {"a":[20]}      | {"a":[10,30]}
          """)
  void aNumberSegmentMatchesNothing(String object, String paths, String filtered, String removed) {
    assertEquals(json(filtered), builtins.filter(ctx, new RegoValue[] {json(object), json(paths)}));
    assertEquals(json(removed), builtins.remove(ctx, new RegoValue[] {json(object), json(paths)}));
  }
}
