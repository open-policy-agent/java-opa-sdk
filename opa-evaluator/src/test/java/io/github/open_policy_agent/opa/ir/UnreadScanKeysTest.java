package io.github.open_policy_agent.opa.ir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Func;
import io.github.open_policy_agent.opa.ir.policy.Funcs;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Plans;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.stmts.ArrayAppendStmt;
import io.github.open_policy_agent.opa.ir.stmts.AssignVarStmt;
import io.github.open_policy_agent.opa.ir.stmts.MakeArrayStmt;
import io.github.open_policy_agent.opa.ir.stmts.NotStmt;
import io.github.open_policy_agent.opa.ir.stmts.ResultSetAddStmt;
import io.github.open_policy_agent.opa.ir.stmts.ScanStmt;
import io.github.open_policy_agent.opa.ir.stmts.Stmt;
import io.github.open_policy_agent.opa.ir.vals.LocalVal;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.List;
import org.junit.jupiter.api.Test;

class UnreadScanKeysTest {

  private static final int INPUT = 0;
  private static final int KEY = 2;
  private static final int VALUE = 3;
  private static final int OUT = 4;
  private static final int COPY = 7;
  private static final List<RegoValue> ELEMENTS =
      List.of(new RegoString("a"), new RegoString("b"), new RegoString("c"));
  private static final List<RegoValue> INDICES = List.of(RegoInt32.of(0), RegoInt32.of(1), RegoInt32.of(2));

  private static Operand local(int index) {
    return new Operand(new LocalVal(index));
  }

  private static Block block(Stmt... stmts) {
    return new Block(List.of(stmts));
  }

  private static Policy plan(Block... blocks) {
    return new Policy(null, new Plans(List.of(new Plan("p", List.of(blocks)))), null);
  }

  @Test
  void findsScanWhoseKeyIsNeverRead() {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block(new ArrayAppendStmt(local(VALUE), OUT)));

    assertTrue(UnreadScanKeys.find(plan(block(scan))).contains(scan));
  }

  @Test
  void keepsKeyReadInsideTheScan() {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block(new ArrayAppendStmt(local(KEY), OUT)));

    assertFalse(UnreadScanKeys.find(plan(block(scan))).contains(scan));
  }

  @Test
  void keepsKeyReadInANestedBlock() {
    Block negated = block(new ArrayAppendStmt(local(KEY), OUT));
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block(new NotStmt(negated)));

    assertFalse(UnreadScanKeys.find(plan(block(scan))).contains(scan));
  }

  @Test
  void keepsKeyReadLaterInTheSamePlan() {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block());

    assertFalse(UnreadScanKeys.find(plan(block(scan), block(new ResultSetAddStmt(KEY)))).contains(scan));
  }

  @Test
  void readsInAnotherFunctionDoNotCount() {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block());
    Func other = new Func("g0.other", List.of(0, 1), KEY, List.of(block(new ResultSetAddStmt(KEY))), List.of("other"));
    Policy policy =
        new Policy(null, new Plans(List.of(new Plan("p", List.of(block(scan))))), new Funcs(List.of(other)));

    assertTrue(UnreadScanKeys.find(policy).contains(scan));
  }

  @Test
  void ignoresCopiesIntoUnreadLocals() {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block(new AssignVarStmt(local(KEY), COPY)));

    assertTrue(UnreadScanKeys.find(plan(block(scan))).contains(scan));
  }

  @Test
  void keepsKeyCopiedIntoAReadLocal() {
    ScanStmt scan =
        new ScanStmt(
            INPUT,
            KEY,
            VALUE,
            block(new AssignVarStmt(local(KEY), COPY), new AssignVarStmt(local(COPY), COPY + 1)));

    assertFalse(UnreadScanKeys.find(plan(block(scan, new ResultSetAddStmt(COPY + 1)))).contains(scan));
  }

  @Test
  void scanStillSetsKeysThatAreRead() {
    assertEquals(INDICES, scanAndCollect(new ArrayAppendStmt(local(KEY), OUT)));
  }

  @Test
  void scanStillSetsKeysCopiedIntoAReadLocal() {
    assertEquals(
        INDICES,
        scanAndCollect(new AssignVarStmt(local(KEY), COPY), new ArrayAppendStmt(local(COPY), OUT)));
  }

  @Test
  void scanWithUnreadKeyStillSetsValues() {
    // As OPA plans some x in xs: the key is copied into a local that nothing reads.
    assertEquals(
        ELEMENTS,
        scanAndCollect(new AssignVarStmt(local(KEY), COPY), new ArrayAppendStmt(local(VALUE), OUT)));
  }

  // Scans an input array with the given body, which appends to an array that is the result.
  private static List<RegoValue> scanAndCollect(Stmt... body) {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block(body));
    Policy policy = plan(block(new MakeArrayStmt(0, OUT), scan, new ResultSetAddStmt(OUT)));
    Evaluator evaluator = new Evaluator.Builder().withPolicy(policy).build();

    RegoValue[] results =
        evaluator.evaluate(
            new EvaluationContext.Builder().withEntrypoint("p").build(),
            new RegoArray(ELEMENTS),
            new RegoObject());

    assertEquals(1, results.length);
    return ((RegoArray) results[0]).getValues();
  }
}
