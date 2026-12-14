package io.github.open_policy_agent.opa.ir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ast.types.RegoValue;
import org.junit.jupiter.api.Test;

class FrameTest {

  @Test
  void tracksDataDerivedLocalsPerIndex() {
    Frame frame = new Frame.Builder().withLocalCapacity(4).build();
    assertFalse(frame.isDataDerived(1));

    frame.markDataDerived(1);
    frame.markDataDerived(3);

    assertTrue(frame.isDataDerived(1));
    assertTrue(frame.isDataDerived(3));
    assertFalse(frame.isDataDerived(0));
    assertFalse(frame.isDataDerived(2));
  }

  @Test
  void ignoresIndicesOutsideTheFrame() {
    Frame frame = new Frame.Builder().withLocalCapacity(2).build();
    frame.markDataDerived(-1);
    frame.markDataDerived(2);

    assertFalse(frame.isDataDerived(-1));
    assertFalse(frame.isDataDerived(2));
    assertFalse(frame.isDataDerived(0));
  }

  @Test
  void subFrameStartsWithoutDataDerivedLocals() {
    Frame frame = new Frame.Builder().withLocalCapacity(3).build();
    frame.markDataDerived(1);

    Frame sub = frame.subFrame(new RegoValue[3]);

    assertFalse(sub.isDataDerived(1));
    assertTrue(frame.isDataDerived(1));
  }
}
