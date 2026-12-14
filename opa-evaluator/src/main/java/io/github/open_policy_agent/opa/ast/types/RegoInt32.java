package io.github.open_policy_agent.opa.ast.types;

import java.math.BigInteger;

public class RegoInt32 implements RegoValue, RegoNumber {
  private int value;
  private String sourceText;

  private static final RegoInt32[] INSTANCES =
      new RegoInt32[] {
        new RegoInt32(0),
        new RegoInt32(1),
        new RegoInt32(2),
        new RegoInt32(3),
        new RegoInt32(4),
        new RegoInt32(5),
        new RegoInt32(6),
        new RegoInt32(7),
        new RegoInt32(8),
        new RegoInt32(9),
        new RegoInt32(10),
        new RegoInt32(11),
        new RegoInt32(12),
        new RegoInt32(13),
        new RegoInt32(14),
        new RegoInt32(15),
        new RegoInt32(16),
        new RegoInt32(17),
        new RegoInt32(18),
        new RegoInt32(19),
        new RegoInt32(20)
      };

  private RegoInt32(int value) {
    this.value = value;
  }

  public RegoInt32(String number) {
    this.value = Integer.parseInt(number);
  }

  public Object nativeValue() {
    return value;
  }

  public void setValue(Integer i) {
    this.value = i;
    this.sourceText = null;
  }

  public Integer getValue() {
    return value;
  }

  public Double getDecimalValue() {
    return (double) value;
  }

  public BigInteger getBigIntValue() {
    return BigInteger.valueOf(value);
  }

  public String getTypeName() { return "number";}

  @Override
  public boolean isFloatText() {
    return sourceText != null;
  }

  @Override
  public String getSourceText() {
    return sourceText;
  }

  void setSourceText(String sourceText) {
    this.sourceText = sourceText;
  }

  /**
   * Same as {@link #of(int)}, kept for callers compiled against the boxed signature.
   *
   * @deprecated use {@link #of(int)}, which does not box the value
   */
  @Deprecated
  public static RegoInt32 of(Integer i) {
    return of(i.intValue());
  }

  // Takes an int, so a scan over a large array does not box every index on the way in.
  public static RegoInt32 of(int i) {
    if (i >= 0 && i <= 20) {
      return INSTANCES[i];
    } else {
      return new RegoInt32(i);
    }
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null) {
      return false;
    }

    if (o instanceof RegoInt32) {
      RegoInt32 other = (RegoInt32) o;
      return value == other.value;
    } else if (o instanceof RegoBigInt) {
      RegoBigInt other = (RegoBigInt) o;
      return other.getBigIntValue().equals(BigInteger.valueOf(value));
    } else if (o instanceof RegoDecimal) {
      RegoDecimal other = (RegoDecimal) o;
      return value == other.getValue();
    }

    return false;
  }

  @Override
  public int hashCode() {
    return Integer.hashCode(value);
  }

  @Override
  public String toString() {
    return sourceText != null ? sourceText : Integer.toString(value);
  }
}
