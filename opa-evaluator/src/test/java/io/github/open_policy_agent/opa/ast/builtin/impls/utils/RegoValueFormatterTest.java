package io.github.open_policy_agent.opa.ast.builtin.impls.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoNull;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

// Expected strings are the output of Go OPA's ast.Value.String() for the same values.
class RegoValueFormatterTest {

  @Test
  void emptySet() {
    assertEquals("set()", RegoValueFormatter.format(new RegoSet(false)));
  }

  @Test
  void setElementsSortedInRegoOrder() {
    final RegoObject obj = new RegoObject();
    obj.setProp(new RegoString("z"), RegoInt32.of(1));
    final RegoSet set = setOf(RegoInt32.of(3), new RegoString("b"), RegoInt32.of(1), RegoNull.INSTANCE, RegoBoolean.TRUE, arrayOf(RegoInt32.of(1)), obj);

    assertEquals("{null, true, 1, 3, \"b\", [1], {\"z\": 1}}", RegoValueFormatter.format(set));
  }

  @Test
  void objectKeysSortedWithNestedValues() {
    final RegoObject obj = new RegoObject();
    obj.setProp(new RegoString("b"), RegoInt32.of(1));
    obj.setProp(new RegoString("a"), setOf(RegoInt32.of(2), RegoInt32.of(1)));
    obj.setProp(RegoInt32.of(1), new RegoString("x"));

    assertEquals("{1: \"x\", \"a\": {1, 2}, \"b\": 1}", RegoValueFormatter.format(obj));
  }

  @Test
  void emptyObjectAndArray() {
    assertEquals("{}", RegoValueFormatter.format(new RegoObject()));
    assertEquals("[]", RegoValueFormatter.format(new RegoArray()));
  }

  @Test
  void arrayKeepsOrderAndEscapesStrings() {
    assertEquals("[1, \"a\\\"b\\\\c\"]", RegoValueFormatter.format(arrayOf(RegoInt32.of(1), new RegoString("a\"b\\c"))));
  }

  @Test
  void stringQuotedLikeGoStrconvQuote() {
    final String raw = "\u0007\b\f\n\r\t\u000B\u0001\u007F\u00e9\u00a0\u200b\uD83D\uDE00\uDB80\uDC00";

    assertEquals("\"\\a\\b\\f\\n\\r\\t\\v\\x01\\x7f\u00e9\\u00a0\\u200b\uD83D\uDE00\\U000f0000\"", RegoValueFormatter.format(new RegoString(raw)));
  }

  @ParameterizedTest
  @CsvSource({"1700000000.123,1700000000.123", "0.0005,0.0005", "-2.5,-2.5", "100.25,100.25", "0.1,0.1", "123456.789,123456.789"})
  void decimalsPrintAsPlainNumbers(double value, String expected) {
    assertEquals(expected, RegoValueFormatter.format(new RegoDecimal(value)));
    assertEquals("[" + expected + "]", RegoValueFormatter.format(arrayOf(new RegoDecimal(value))));
  }

  @Test
  void aCharacterNewerThanTheJdkIsNotEscaped() {
    final String newEmoji = new String(Character.toChars(0x1FAE0));

    assertEquals("\"" + newEmoji + "\"", RegoValueFormatter.format(new RegoString(newEmoji)));
  }

  @Test
  void aSetOfObjectsIsSortedByTheirValues() {
    assertEquals("{{\"n\": 9}, {\"n\": 10}}", RegoValueFormatter.format(setOf(objectOf("n", 10), objectOf("n", 9))));
  }

  @Test
  void aSetOfSetsIsSortedByTheirElements() {
    final RegoSet small = setOf(RegoInt32.of(5));
    final RegoSet large = setOf(RegoInt32.of(1), RegoInt32.of(2), RegoInt32.of(3));

    assertEquals("{{1, 2, 3}, {5}}", RegoValueFormatter.format(setOf(small, large)));
  }

  @Test
  void stringsInASetAreSortedByCodePoint() {
    assertEquals("{\"\uff61\", \"\uD83D\uDE00\"}", RegoValueFormatter.format(setOf(new RegoString("\uD83D\uDE00"), new RegoString("\uff61"))));
  }

  private static RegoObject objectOf(String key, int value) {
    final RegoObject object = new RegoObject();
    object.setProp(new RegoString(key), RegoInt32.of(value));
    return object;
  }

  private static RegoSet setOf(RegoValue... values) {
    final RegoSet set = new RegoSet(false);
    for (RegoValue v : values) {
      set.addValue(v);
    }
    return set;
  }

  private static RegoArray arrayOf(RegoValue... values) {
    final RegoArray arr = new RegoArray();
    List.of(values).forEach(arr::addValue);
    return arr;
  }
}
