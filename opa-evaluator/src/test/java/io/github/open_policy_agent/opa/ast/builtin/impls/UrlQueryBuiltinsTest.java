package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

// Expected values from OPA URL query encoding.
class UrlQueryBuiltinsTest {

  private final UrlQueryBuiltins builtins = new UrlQueryBuiltins();
  private final EvaluationContext ctx = new EvaluationContext.Builder().build();

  static Stream<Arguments> encodeCases() {
    return Stream.of(
        Arguments.of("", ""),
        Arguments.of("a", "a"),
        Arguments.of("a=b+1", "a%3Db%2B1"),
        Arguments.of("hello world", "hello+world"),
        Arguments.of("a&b=c", "a%26b%3Dc"),
        Arguments.of("hello@world.com", "hello%40world.com"));
  }

  @ParameterizedTest
  @MethodSource("encodeCases")
  void encodeMatchesOpa(String input, String expected) {
    assertEquals(
        new RegoString(expected),
        builtins.encode(ctx, new RegoValue[] { new RegoString(input) }));
  }

  static Stream<Arguments> decodeCases() {
    return Stream.of(
        Arguments.of("", ""),
        Arguments.of("abc", "abc"),
        Arguments.of("a%3Db%2B1", "a=b+1"),
        Arguments.of("hello+world", "hello world"),
        Arguments.of("%40", "@"),
        Arguments.of("%C3%A9", "é"));
  }

  @ParameterizedTest
  @MethodSource("decodeCases")
  void decodeMatchesOpa(String input, String expected) {
    assertEquals(
        new RegoString(expected),
        builtins.decode(ctx, new RegoValue[] { new RegoString(input) }));
  }

  @Test
  void encodeObjectEmpty() {
    RegoObject input = new RegoObject();

    assertEquals(new RegoString(""), builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectStrings() {
    RegoObject input = new RegoObject();

    input.setProperty("c", new RegoString("d"));
    input.setProperty("a", new RegoString("b"));

    assertEquals(
        new RegoString("a=b&c=d"), builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectEscapesValues() {
    RegoObject input = new RegoObject();

    input.setProperty("a", new RegoString("c=b+1"));

    assertEquals(
        new RegoString("a=c%3Db%2B1"), builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectArray() {
    RegoObject input = new RegoObject();

    RegoArray values = new RegoArray();
    values.addValue(new RegoString("b+1"));
    values.addValue(new RegoString("c+2"));

    input.setProperty("a", values);

    assertEquals(
        new RegoString("a=b%2B1&a=c%2B2"),
        builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectSet() {
    RegoObject input = new RegoObject();

    RegoSet values = new RegoSet(false);
    values.addValue(new RegoString("b+1"));

    input.setProperty("a", values);

    assertEquals(
        new RegoString("a=b%2B1"), builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectSetSortsValues() {
    RegoObject input = new RegoObject();

    RegoSet values = new RegoSet(false);
    values.addValue(new RegoString("z"));
    values.addValue(new RegoString("a"));

    input.setProperty("a", values);

    assertEquals(
        new RegoString("a=a&a=z"),
        builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void decodeObjectRepeatedKeys() {
    RegoObject expected = new RegoObject();

    RegoArray aValues = new RegoArray();
    aValues.addValue(new RegoString("value_a1"));
    aValues.addValue(new RegoString("value_a2"));

    RegoArray bValues = new RegoArray();
    bValues.addValue(new RegoString("value_b"));

    expected.setProperty("a", aValues);
    expected.setProperty("b", bValues);

    assertEquals(
        expected,
        builtins.decodeObject(
            ctx, new RegoValue[] { new RegoString("a=value_a1&b=value_b&a=value_a2") }));
  }

  @Test
  void decodeObjectKeyWithoutValue() {
    RegoObject expected = new RegoObject();

    RegoArray aValues = new RegoArray();
    aValues.addValue(new RegoString("value_a1"));

    RegoArray bValues = new RegoArray();
    bValues.addValue(new RegoString(""));

    expected.setProperty("a", aValues);
    expected.setProperty("b", bValues);

    assertEquals(
        expected,
        builtins.decodeObject(ctx, new RegoValue[] { new RegoString("a=value_a1&b") }));
  }

  @Test
  void decodeObjectEmpty() {
    assertEquals(
        new RegoObject(), builtins.decodeObject(ctx, new RegoValue[] { new RegoString("") }));
  }

  @Test
  void decodeInvalidPercentEncoding() {
    assertThrows(
        IllegalArgumentException.class,
        () -> builtins.decode(ctx, new RegoValue[] { new RegoString("hello%2") }));
  }

  @Test
  void decodeObjectEncodedKeyAndValue() {
    RegoObject expected = new RegoObject();

    RegoArray values = new RegoArray();
    values.addValue(new RegoString("hello world"));

    expected.setProperty("my key", values);

    assertEquals(
        expected,
        builtins.decodeObject(ctx, new RegoValue[] { new RegoString("my+key=hello+world") }));
  }

  @Test
  void decodeObjectSingleValueIsArray() {
    RegoObject expected = new RegoObject();

    RegoArray values = new RegoArray();
    values.addValue(new RegoString("one"));

    expected.setProperty("a", values);

    assertEquals(
        expected, builtins.decodeObject(ctx, new RegoValue[] { new RegoString("a=one") }));
  }

  @Test
  void decodeObjectRejectsUnescapedSemicolon() {
    assertThrows(
        IllegalArgumentException.class,
        () -> builtins.decodeObject(
            ctx, new RegoValue[] { new RegoString("name=chirag;age=22") }));
  }

  @Test
  void encodeObjectRejectsInvalidScalarValue() {
    RegoObject input = new RegoObject();
    input.setProperty("age", RegoInt32.of(22));

    assertThrows(
        IllegalArgumentException.class,
        () -> builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectRejectsInvalidArrayElement() {
    RegoObject input = new RegoObject();

    RegoArray values = new RegoArray();
    values.addValue(new RegoString("Chirag"));
    values.addValue(RegoInt32.of(22));

    input.setProperty("user", values);

    assertThrows(
        IllegalArgumentException.class,
        () -> builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void encodeObjectRejectsInvalidSetElement() {
    RegoObject input = new RegoObject();

    RegoSet values = new RegoSet(false);
    values.addValue(new RegoString("Chirag"));
    values.addValue(RegoInt32.of(22));

    input.setProperty("user", values);

    assertThrows(
        IllegalArgumentException.class,
        () -> builtins.encodeObject(ctx, new RegoValue[] { input }));
  }

  @Test
  void decodeRejectsInvalidHexEscape() {
    assertThrows(
        IllegalArgumentException.class,
        () -> builtins.decode(ctx, new RegoValue[] { new RegoString("%ZZ") }));
  }

  @Test
  void decodeObjectIgnoresEmptyQueryComponents() {
    RegoObject expected = new RegoObject();

    RegoArray aValues = new RegoArray();
    aValues.addValue(new RegoString("1"));

    RegoArray bValues = new RegoArray();
    bValues.addValue(new RegoString("2"));

    expected.setProperty("a", aValues);
    expected.setProperty("b", bValues);

    assertEquals(
        expected, builtins.decodeObject(ctx, new RegoValue[] { new RegoString("a=1&&b=2") }));
  }

  @Test
  void decodeObjectHandlesEmptyValue() {
    RegoObject expected = new RegoObject();

    RegoArray values = new RegoArray();
    values.addValue(new RegoString(""));

    expected.setProperty("a", values);

    assertEquals(expected, builtins.decodeObject(ctx, new RegoValue[] { new RegoString("a=") }));
  }

  @Test
  void encodeHandlesUnicode() {
    assertEquals(
        new RegoString("%C3%A9"),
        builtins.encode(ctx, new RegoValue[] { new RegoString("é") }));
  }
}
