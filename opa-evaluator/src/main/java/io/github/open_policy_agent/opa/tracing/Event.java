package io.github.open_policy_agent.opa.tracing;

import java.util.Objects;
import io.github.open_policy_agent.opa.ir.Location;

public class Event {
  private final Operation op;
  private final Location location;
  private final String message;

  public Event(Operation op, Location location) {
    this(op, location, null);
  }

  public Event(Operation op, Location location, String message) {
    this.op = op;
    this.location = location;
    this.message = message;
  }

  public Operation getOp() {
    return op;
  }

  public Location getLocation() {
    return location;
  }

  public String getMessage() {
    return message;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }

    Event event = (Event) o;

    if (op != event.op) {
      return false;
    }
    if (!Objects.equals(message, event.message)) {
      return false;
    }
    return Objects.equals(location, event.location);
  }

  @Override
  public String toString() {
    if (location == null) {
      return message == null ? "" : "op=" + op + ",message=" + message;
    }
    return "op="
        + op
        + ",file="
        + location.getFile()
        + ",row="
        + location.getRow()
        + ",col="
        + location.getCol()
        + (message == null ? "" : ",message=" + message);
  }

  @Override
  public int hashCode() {
    int result = op != null ? op.hashCode() : 0;
    result = 31 * result + (location != null ? location.hashCode() : 0);
    result = 31 * result + (message != null ? message.hashCode() : 0);
    return result;
  }
}
