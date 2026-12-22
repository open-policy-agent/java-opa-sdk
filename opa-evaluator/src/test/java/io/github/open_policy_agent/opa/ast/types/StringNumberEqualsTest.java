package io.github.open_policy_agent.opa.ast.types;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A string never equals a number, in either order. */
class StringNumberEqualsTest {

  private static final RegoValue[] NUMBERS = {
    RegoInt32.of(1), RegoInt32.of(0), new RegoBigInt(BigInteger.ONE.shiftLeft(40)), new RegoDecimal(1.5), new RegoDecimal(1.0), TypeUtils.parseStringToNumber("1.0")
  };

  @ParameterizedTest(name = "[{0}]")
  @ValueSource(strings = {"1", "0", "01", " 1", "1.0", "1e0", "1.5", "1099511627776", "abc", ""})
  void aStringNeverEqualsANumber(String text) {
    final RegoString string = new RegoString(text);

    for (RegoValue number : NUMBERS) {
      assertFalse(string.equals(number), text + " equals " + number);
      assertFalse(number.equals(string), number + " equals " + text);
    }
  }

  @Test
  void stringsAndNumbersStillEqualTheirOwnKind() {
    assertTrue(new RegoString("1").equals(new RegoString("1")));
    assertEquals(new RegoString("1").hashCode(), new RegoString("1").hashCode());
    assertTrue(RegoInt32.of(1).equals(new RegoDecimal(1.0)));
    assertTrue(new RegoDecimal(1.0).equals(RegoInt32.of(1)));
    assertTrue(new RegoBigInt(BigInteger.ONE.shiftLeft(40)).equals(new RegoDecimal(Math.pow(2, 40))));
  }
}
