package io.github.open_policy_agent.opa.ast.types;


import java.util.Objects;

public class RegoString implements RegoValue {
  private final String value;

  public RegoString(String value) {
    this.value = value;
  }

  public String getValue() {
    return value;
  }


  @Override
  public Object nativeValue() {
    return value;
  }

  @Override
  public int length() {
    return value.codePointCount(0, value.length());
  }

  public String getTypeName() { return "string";}

  @Override
  public String toString() {
    return value==null?"null":"\""+value+"\"";  //This formatting is for readability in the debugger
  }

  @Override
  public final boolean equals(Object o) {
    return o instanceof RegoString && value.equals(((RegoString) o).getValue());
  }

  @Override
  public int hashCode() {
    return Objects.hashCode(value);
  }
}
