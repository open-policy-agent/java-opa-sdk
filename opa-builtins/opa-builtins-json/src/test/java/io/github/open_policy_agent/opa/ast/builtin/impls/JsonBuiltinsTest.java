package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ast.types.RegoBigInt;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonBuiltinsTest {

  private final JsonBuiltins builtins = new JsonBuiltins();

  @Test
  void registersYamlIsValidBuiltin() {
    assertTrue(builtins.builtins().containsKey("yaml.is_valid"));
  }

  @Test
  void yamlIsValidReturnsTrueForValidYaml() {
    RegoValue[] args = {new RegoString("name: opa\nvalues:\n  - sdk\n  - java\n")};

    assertEquals(RegoBoolean.TRUE, builtins.yamlIsValid(null, args));
  }

  @Test
  void yamlIsValidReturnsFalseForInvalidYaml() {
    RegoValue[] args = {new RegoString("name: [unterminated")};

    assertEquals(RegoBoolean.FALSE, builtins.yamlIsValid(null, args));
  }

  @Test
  void yamlIsValidReturnsFalseForNonStringInput() {
    RegoValue[] args = {RegoBoolean.TRUE};

    assertEquals(RegoBoolean.FALSE, builtins.yamlIsValid(null, args));
  }

  @Test
  void pointerEscapeEscapesTildeAndSlashPerRfc6901() {
    assertEquals(new RegoString(""), builtins.pointerEscape(null, new RegoValue[] {new RegoString("")}));
    assertEquals(
        new RegoString("abc"), builtins.pointerEscape(null, new RegoValue[] {new RegoString("abc")}));
    assertEquals(
        new RegoString("a~1b~0c"),
        builtins.pointerEscape(null, new RegoValue[] {new RegoString("a/b~c")}));
    // Already-escaped input is escaped again: "~1" is data here, not an escape sequence.
    assertEquals(
        new RegoString("~01"), builtins.pointerEscape(null, new RegoValue[] {new RegoString("~1")}));
    assertTrue(builtins.builtins().containsKey("json.pointer_escape"));
  }

  @Test
  void isValidReturnsFalseForEmptyAndBlankInput() {
    assertEquals(RegoBoolean.FALSE, builtins.isValid(null, new RegoValue[] {new RegoString("")}));
    assertEquals(RegoBoolean.FALSE, builtins.isValid(null, new RegoValue[] {new RegoString("  ")}));
  }

  @Test
  void isValidReturnsTrueForValidJson() {
    assertEquals(RegoBoolean.TRUE, builtins.isValid(null, new RegoValue[] {new RegoString("{\"a\": 1}")}));
    assertEquals(RegoBoolean.TRUE, builtins.isValid(null, new RegoValue[] {new RegoString("null")}));
  }

  @Test
  void unmarshalGivesAnUnpairedSurrogateTheReplacementCharacterLikeOpa() {
    final RegoValue json = new RegoString("{\"k\": \"v\\ude00\", \"pair\": \"x\\ud83d\\ude00y\"}");

    final RegoObject result =
        (RegoObject) builtins.unmarshal(new EvaluationContext.Builder().build(), new RegoValue[] {json});

    assertEquals("v\uFFFD", ((RegoString) result.getProperty("k")).getValue());
    assertEquals("x\uD83D\uDE00y", ((RegoString) result.getProperty("pair")).getValue());
  }

  @Test
  void yamlUnmarshalGivesAnUnpairedSurrogateTheReplacementCharacterInKeysAndValues() {
    final RegoValue yaml = new RegoString("\"k\\uD83Dz\": \"v\\uDE00\"");

    final RegoObject result =
        (RegoObject) builtins.yamlUnmarshal(new EvaluationContext.Builder().build(), new RegoValue[] {yaml});

    assertEquals("v\uFFFD", ((RegoString) result.getProperty("k\uFFFDz")).getValue());
  }

  @ParameterizedTest
  @ValueSource(doubles = {2.5, -0.5, 0.25})
  void marshalWritesADecimalKeyAsTheNumber(double key) {
    final RegoObject object = new RegoObject();
    object.setProp(new RegoDecimal(key), RegoInt32.of(1));

    assertEquals(new RegoString("{\"" + key + "\":1}"), marshal(object));
  }

  @Test
  void marshalWritesALargeIntegerKeyAsTheNumber() {
    final RegoObject object = new RegoObject();
    object.setProp(new RegoBigInt(123456789012L), RegoInt32.of(1));

    assertEquals(new RegoString("{\"123456789012\":1}"), marshal(object));
  }

  @Test
  void marshalSortsNumberKeysAsStrings() {
    final RegoObject object = new RegoObject();
    object.setProp(RegoInt32.of(10), new RegoString("c"));
    object.setProp(RegoInt32.of(2), new RegoString("b"));
    object.setProp(new RegoDecimal(1.5), new RegoString("a"));

    assertEquals(new RegoString("{\"1.5\":\"a\",\"10\":\"c\",\"2\":\"b\"}"), marshal(object));
  }

  private RegoValue marshal(RegoValue value) {
    return builtins.marshal(new EvaluationContext.Builder().build(), new RegoValue[] {value});
  }
}
