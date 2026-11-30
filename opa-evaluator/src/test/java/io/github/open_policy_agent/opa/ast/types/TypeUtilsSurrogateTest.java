package io.github.open_policy_agent.opa.ast.types;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TypeUtilsSurrogateTest {

  @Test
  void textWithoutLoneSurrogatesIsReturnedUnchanged() {
    final String text = "plain \uD83D\uDE00 text";
    assertThat(TypeUtils.replaceLoneSurrogates(text)).isSameAs(text);
  }

  @Test
  void loneSurrogatesBecomeReplacementCharacters() {
    assertThat(TypeUtils.replaceLoneSurrogates("a\uD83Db")).isEqualTo("a\uFFFDb");
    assertThat(TypeUtils.replaceLoneSurrogates("a\uDE00b")).isEqualTo("a\uFFFDb");
    assertThat(TypeUtils.replaceLoneSurrogates("\uD83D")).isEqualTo("\uFFFD");
    assertThat(TypeUtils.replaceLoneSurrogates("\uDE00\uD83D")).isEqualTo("\uFFFD\uFFFD");
  }

  @Test
  void validPairsSurviveAroundLoneSurrogates() {
    assertThat(TypeUtils.replaceLoneSurrogates("\uD83D\uD83D\uDE00\uDE00")).isEqualTo("\uFFFD\uD83D\uDE00\uFFFD");
    assertThat(TypeUtils.replaceLoneSurrogates("\uD83D\uDE00\uD83D")).isEqualTo("\uD83D\uDE00\uFFFD");
  }

  @Test
  void decodedStringReplacesLoneSurrogates() {
    assertThat(TypeUtils.decodedString("a\uD83D").getValue()).isEqualTo("a\uFFFD");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 510, 511, 512, 513, 1023, 1024, 1999})
  void aLoneSurrogateIsReplacedAtAnyPositionOfALongString(int position) {
    final String filler = "x".repeat(2000);

    assertThat(TypeUtils.replaceLoneSurrogates(filler.substring(0, position) + "\uD83D" + filler.substring(position + 1)))
        .isEqualTo(filler.substring(0, position) + "\uFFFD" + filler.substring(position + 1));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 510, 511, 512, 1022, 1023, 1024})
  void aPairAcrossABlockBoundaryIsKept(int position) {
    final String filler = "x".repeat(2000);
    final String text = filler.substring(0, position) + "\uD83D\uDE00" + filler.substring(position + 2);

    assertThat(TypeUtils.replaceLoneSurrogates(text)).isEqualTo(text);
  }

  @Test
  void aLongStringWithoutSurrogatesIsReturnedUnchanged() {
    final String text = "\u00e9\u4e2d".repeat(3000);

    assertThat(TypeUtils.replaceLoneSurrogates(text)).isSameAs(text);
    assertThat(TypeUtils.replaceLoneSurrogates("")).isEmpty();
  }
}
