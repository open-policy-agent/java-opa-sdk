package io.github.open_policy_agent.opa.ast.types;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Whole-number text and numbers as OPA reads them ({@code util.Atoi64} and {@code ast.Number.Int64}); array index results come from {@code opa eval} (OPA 1.23.3). */
class TypeUtilsWholeNumberTest {

  @ParameterizedTest(name = "[{0}] -> {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "0|0",
        "1|1",
        "+1|1",
        "1.0|1",
        ".|0",
        ".0|0",
        "9223372036854775807|9223372036854775807",
        "-9223372036854775808|-9223372036854775808"
      })
  void atoi64ReadsWholeNumberText(String text, long expected) {
    assertEquals(expected, TypeUtils.atoi64(text));
  }

  @ParameterizedTest(name = "[{0}]")
  @ValueSource(strings = {"", "+", "-", " 1", "1 ", "1e0", "1.5", "1..0", "0x1", "00000000000000000001", "1.000000000000000000", "9223372036854775808", "-9223372036854775809"})
  void atoi64RejectsEverythingElse(String text) {
    assertNull(TypeUtils.atoi64(text));
  }

  @Test
  void aNumberIsWholeByItsTextWhenItHasOne() {
    assertEquals(1L, TypeUtils.wholeNumber((RegoNumber) TypeUtils.parseStringToNumber("1.0")));
    assertNull(TypeUtils.wholeNumber((RegoNumber) TypeUtils.parseStringToNumber("1e0")));
  }

  @Test
  void aNumberWithoutTextIsWholeByItsValue() {
    assertEquals(7L, TypeUtils.wholeNumber(RegoInt32.of(7)));
    assertEquals(4294967296L, TypeUtils.wholeNumber(new RegoBigInt(4294967296L)));
    assertEquals(1L, TypeUtils.wholeNumber(new RegoDecimal(1.0)));
    assertNull(TypeUtils.wholeNumber(new RegoDecimal(1.5)));
    assertEquals(Long.MIN_VALUE, TypeUtils.wholeNumber(new RegoDecimal(-0x1p63)));
    assertNull(TypeUtils.wholeNumber(new RegoDecimal(Double.NaN)));
    assertNull(TypeUtils.wholeNumber(new RegoDecimal(Double.POSITIVE_INFINITY)));
    assertNull(TypeUtils.wholeNumber(new RegoDecimal(1e19)));
    assertNull(TypeUtils.wholeNumber(new RegoBigInt(BigInteger.TWO.pow(63))));
  }
}
