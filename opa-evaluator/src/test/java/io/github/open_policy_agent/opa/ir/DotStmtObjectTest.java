package io.github.open_policy_agent.opa.ir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoNull;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Plans;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.stmts.AssignVarStmt;
import io.github.open_policy_agent.opa.ir.stmts.DotStmt;
import io.github.open_policy_agent.opa.ir.stmts.ResultSetAddStmt;
import io.github.open_policy_agent.opa.ir.stmts.Stmt;
import io.github.open_policy_agent.opa.ir.vals.LocalVal;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.List;
import org.junit.jupiter.api.Test;

/** DotStmt on an object, looking the key in the input up in data. */
class DotStmtObjectTest {

  private static final int INPUT = 0;
  private static final int DATA = 1;
  private static final int COPY = 2;
  private static final int OUT = 3;

  private static Operand local(int index) {
    return new Operand(new LocalVal(index));
  }

  private static RegoObject object(RegoValue key, RegoValue value) {
    RegoObject object = new RegoObject();
    object.setProp(key, value);
    return object;
  }

  private static RegoValue[] eval(RegoValue input, RegoObject data, Stmt... stmts) {
    Policy policy = new Policy(null, new Plans(List.of(new Plan("p", List.of(new Block(List.of(stmts)))))), null);
    Evaluator evaluator = new Evaluator.Builder().withPolicy(policy).build();
    return evaluator.evaluate(new EvaluationContext.Builder().withEntrypoint("p").build(), input, data);
  }

  private static RegoValue[] lookUp(RegoValue key, RegoObject data) {
    return eval(key, data, new DotStmt(local(DATA), local(INPUT), OUT), new ResultSetAddStmt(OUT));
  }

  @Test
  void findsAPresentKey() {
    RegoString value = new RegoString("x");

    assertArrayEquals(new RegoValue[] {value}, lookUp(new RegoString("a"), object(new RegoString("a"), value)));
  }

  @Test
  void aMissingKeyIsUndefined() {
    assertEquals(0, lookUp(new RegoString("b"), object(new RegoString("a"), new RegoString("x"))).length);
  }

  @Test
  void aKeyHoldingNoValueGivesNull() {
    assertArrayEquals(
        new RegoValue[] {RegoNull.INSTANCE}, lookUp(new RegoString("a"), object(new RegoString("a"), null)));
  }

  @Test
  void aNumberKeyIsFoundAsItself() {
    RegoString value = new RegoString("y");

    assertArrayEquals(new RegoValue[] {value}, lookUp(RegoInt32.of(2), object(RegoInt32.of(2), value)));
  }

  @Test
  void aNumberKeyMatchesItsTextInData() {
    RegoString value = new RegoString("x");

    assertArrayEquals(new RegoValue[] {value}, lookUp(RegoInt32.of(2), object(new RegoString("2"), value)));
  }

  @Test
  void aNumberKeyMatchingTextHoldingNoValueGivesNull() {
    assertArrayEquals(
        new RegoValue[] {RegoNull.INSTANCE}, lookUp(RegoInt32.of(2), object(new RegoString("2"), null)));
  }

  @Test
  void aNumberKeyWithoutMatchingTextIsUndefined() {
    assertEquals(0, lookUp(RegoInt32.of(3), object(new RegoString("2"), new RegoString("x"))).length);
  }

  @Test
  void aNumberKeyDoesNotMatchTextOnceDataIsCopiedToAVariable() {
    RegoValue[] results =
        eval(
            RegoInt32.of(2),
            object(new RegoString("2"), new RegoString("x")),
            new AssignVarStmt(local(DATA), COPY),
            new DotStmt(local(COPY), local(INPUT), OUT),
            new ResultSetAddStmt(OUT));

    assertEquals(0, results.length);
  }
}
