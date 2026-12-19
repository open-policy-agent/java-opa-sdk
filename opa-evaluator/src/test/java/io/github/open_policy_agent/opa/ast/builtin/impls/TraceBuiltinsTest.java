package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ast.builtin.BuiltinRegistry;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ir.Evaluator;
import io.github.open_policy_agent.opa.ir.Operand;
import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Plans;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.policy.Static;
import io.github.open_policy_agent.opa.ir.policy.StringConst;
import io.github.open_policy_agent.opa.ir.stmts.CallStmt;
import io.github.open_policy_agent.opa.ir.stmts.ReturnLocalStmt;
import io.github.open_policy_agent.opa.ir.vals.StringIndexVal;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import io.github.open_policy_agent.opa.rego.TypeError;
import io.github.open_policy_agent.opa.tracing.BufferedQueryTracer;
import io.github.open_policy_agent.opa.tracing.Event;
import io.github.open_policy_agent.opa.tracing.Operation;
import io.github.open_policy_agent.opa.tracing.TracePrinter;
import java.util.List;
import org.junit.jupiter.api.Test;

class TraceBuiltinsTest {

  private static final String MESSAGE = "hello trace";

  private static RegoValue[] evaluate(BufferedQueryTracer tracer) {
    CallStmt call = new CallStmt("trace", List.of(new Operand(new StringIndexVal(0))), 2);
    call.setLocation(0, 3, 5, 3, 18);
    Block block = new Block(List.of(call, new ReturnLocalStmt(2)));
    Plan plan = new Plan("test_entrypoint", List.of(block));
    Plans plans = new Plans(List.of(plan));
    Static staticData = new Static(List.of(new StringConst(MESSAGE)), null, null);
    Policy policy = new Policy(staticData, plans, null);
    Evaluator evaluator = new Evaluator.Builder().withPolicy(policy).build();
    EvaluationContext.Builder builder =
        new EvaluationContext.Builder().withEntrypoint("test_entrypoint");
    if (tracer != null) {
      builder.withTracer(tracer);
    }
    return evaluator.evaluate(builder.build(), new RegoObject(), new RegoObject());
  }

  @Test
  void traceIsRegisteredInBuiltinRegistry() {
    assertTrue(BuiltinRegistry.ALL_BUILTINS.containsKey("trace"));
  }

  @Test
  void traceEmitsNoteEventWhenTracingIsEnabled() {
    BufferedQueryTracer tracer = new BufferedQueryTracer();
    RegoValue[] result = evaluate(tracer);

    assertEquals(1, result.length);
    assertEquals(RegoBoolean.TRUE, result[0]);

    List<Event> notes =
        tracer.getEvents().stream().filter(e -> e.getOp() == Operation.NOTE).toList();
    assertEquals(1, notes.size());
    Event note = notes.get(0);
    assertEquals(MESSAGE, note.getMessage());
    assertEquals(3, note.getLocation().getRow());
    assertEquals(5, note.getLocation().getCol());
  }

  @Test
  void traceReturnsTrueWithoutTracer() {
    RegoValue[] result = evaluate(null);

    assertEquals(1, result.length);
    assertEquals(RegoBoolean.TRUE, result[0]);
  }

  @Test
  void traceRejectsNonStringArgument() {
    EvaluationContext ctx = new EvaluationContext.Builder().build();
    assertThrows(
        TypeError.class,
        () ->
            TraceBuiltins.builtins()
                .get("trace")
                .apply(ctx, new RegoValue[] {new RegoObject()}));
  }

  @Test
  void tracePrinterRendersNoteMessage() {
    BufferedQueryTracer tracer = new BufferedQueryTracer();
    evaluate(tracer);

    String printed = TracePrinter.traceToString(tracer);
    assertTrue(printed.contains("Note \"" + MESSAGE + "\""), printed);
  }
}
