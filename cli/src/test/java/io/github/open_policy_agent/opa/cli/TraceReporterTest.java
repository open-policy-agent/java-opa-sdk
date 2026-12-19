package io.github.open_policy_agent.opa.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ir.Location;
import io.github.open_policy_agent.opa.tracing.Event;
import io.github.open_policy_agent.opa.tracing.Operation;
import io.github.open_policy_agent.opa.tracing.QueryTracer;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class TraceReporterTest {

  private static QueryTracer tracerOf(Event... events) {
    return new QueryTracer() {
      @Override
      public void traceEvent(Event event) {}

      @Override
      public List<Event> getEvents() {
        return List.of(events);
      }
    };
  }

  @Test
  void noteEventPrintsItsMessage() {
    Event note = new Event(Operation.NOTE, new Location(0, 3, 5), "hello trace");
    Event note2 = new Event(Operation.NOTE, new Location(0, 3, 5), "second note");
    String out = capture(() -> new TraceReporter().printTraceOutput(
        List.of(tracerOf(note, note2)), new String[] {"test.rego"}));

    assertTrue(out.contains("Note \"hello trace\""), out);
    assertTrue(out.contains("Note \"second note\""), out);
  }

  private static String capture(Runnable action) {
    PrintStream old = System.out;
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    try {
      action.run();
    } finally {
      System.setOut(old);
    }
    return buffer.toString(StandardCharsets.UTF_8);
  }
}
