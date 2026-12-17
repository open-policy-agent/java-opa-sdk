package io.github.open_policy_agent.opa.ir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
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
import io.github.open_policy_agent.opa.ir.stmts.BlockStmt;
import io.github.open_policy_agent.opa.ir.stmts.BreakStmt;
import io.github.open_policy_agent.opa.ir.stmts.MakeArrayStmt;
import io.github.open_policy_agent.opa.ir.stmts.NopStmt;
import io.github.open_policy_agent.opa.ir.stmts.NotStmt;
import io.github.open_policy_agent.opa.ir.stmts.ResultSetAddStmt;
import io.github.open_policy_agent.opa.ir.stmts.ScanStmt;
import io.github.open_policy_agent.opa.ir.stmts.Stmt;
import io.github.open_policy_agent.opa.ir.stmts.WithStmt;
import io.github.open_policy_agent.opa.ir.vals.LocalVal;
import io.github.open_policy_agent.opa.profiling.StatementProfiler;
import io.github.open_policy_agent.opa.profiling.StatementProfiler.StatementSummary;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NoEffectBlocksTest {

  private static final int INPUT = 0;
  private static final int KEY = 2;
  private static final int VALUE = 3;
  private static final int OUT = 4;
  private static final List<RegoValue> ELEMENTS =
      List.of(new RegoString("a"), new RegoString("b"), new RegoString("c"));

  private static Operand local(int index) {
    return new Operand(new LocalVal(index));
  }

  private static Block block(Stmt... stmts) {
    return new Block(List.of(stmts));
  }

  private static BlockStmt blockStmt(Block... blocks) {
    return new BlockStmt(List.of(blocks));
  }

  // What OPA's planner emits in the body of some x in xs.
  private static BlockStmt someInBlock() {
    return blockStmt(block(blockStmt(block(new BreakStmt(1))), new BreakStmt(1)));
  }

  private static Policy plan(Block... blocks) {
    return new Policy(null, new Plans(List.of(new Plan("p", List.of(blocks)))), null);
  }

  @Test
  void findsTheBlockPlannedForSomeIn() {
    BlockStmt stmt = someInBlock();

    assertTrue(NoEffectBlocks.find(plan(block(stmt))).contains(stmt));
  }

  @Test
  void findsBlocksThatFailBeforeDoingAnything() {
    BlockStmt failsFirst = blockStmt(block(new NopStmt(), new BreakStmt(0), new ArrayAppendStmt(local(VALUE), OUT)));
    BlockStmt empty = blockStmt(block());

    Policy policy = plan(block(failsFirst, empty));

    assertTrue(NoEffectBlocks.find(policy).contains(failsFirst));
    assertTrue(NoEffectBlocks.find(policy).contains(empty));
  }

  @Test
  void keepsABlockThatDoesSomething() {
    BlockStmt stmt = blockStmt(block(new ArrayAppendStmt(local(VALUE), OUT)));

    assertFalse(NoEffectBlocks.find(plan(block(stmt))).contains(stmt));
  }

  @Test
  void keepsABlockWhoseBreakEndsTheEnclosingBlock() {
    // Break 1 leaves the block statement's own block and the one holding the statement.
    BlockStmt stmt = blockStmt(block(new BreakStmt(1)));
    BlockStmt further = blockStmt(block(blockStmt(block(new BreakStmt(2)))));

    Policy policy = plan(block(stmt, further));

    assertFalse(NoEffectBlocks.find(policy).contains(stmt));
    assertFalse(NoEffectBlocks.find(policy).contains(further));
  }

  @Test
  void keepsABlockThatRunsSomethingAfterAnInnerBlockCompletes() {
    BlockStmt stmt = blockStmt(block(blockStmt(block()), new ArrayAppendStmt(local(VALUE), OUT)));

    assertFalse(NoEffectBlocks.find(plan(block(stmt))).contains(stmt));
  }

  @Test
  void findsBlocksInsideScansNegationsWithsAndFunctions() {
    BlockStmt inScan = someInBlock();
    BlockStmt inNot = someInBlock();
    BlockStmt inWith = someInBlock();
    BlockStmt inKeptBlock = someInBlock();
    BlockStmt inFunc = someInBlock();
    Func func = new Func("g0.f", List.of(0, 1), OUT, List.of(block(inFunc)), List.of("f"));
    Policy policy =
        new Policy(
            null,
            new Plans(
                List.of(
                    new Plan(
                        "p",
                        List.of(
                            block(
                                new ScanStmt(INPUT, KEY, VALUE, block(inScan)),
                                new NotStmt(block(inNot)),
                                new WithStmt(INPUT, List.of(), local(VALUE), block(inWith)),
                                blockStmt(block(inKeptBlock, new ArrayAppendStmt(local(VALUE), OUT)))))))),
            new Funcs(List.of(func)));

    assertEquals(5, NoEffectBlocks.find(policy).size());
    assertTrue(NoEffectBlocks.find(policy).containsAll(List.of(inScan, inNot, inWith, inKeptBlock, inFunc)));
  }

  @Test
  void scanThroughASkippedBlockStillVisitsEveryElement() {
    assertEquals(ELEMENTS, scanAndCollect(evalContext(), someInBlock(), new ArrayAppendStmt(local(VALUE), OUT)));
  }

  @Test
  void aBlockThatEndsTheEnclosingBlockStillDoes() {
    assertEquals(List.of(), scanAndCollect(evalContext(), blockStmt(block(new BreakStmt(1))), new ArrayAppendStmt(local(VALUE), OUT)));
  }

  @Test
  void aStatementProfilerStillSeesTheSkippableStatements() {
    List<String> started = new ArrayList<>();
    EvaluationContext ctx =
        new EvaluationContext.Builder()
            .withEntrypoint("p")
            .withStatementProfiler(
                new StatementProfiler() {
                  @Override
                  public void startStatement(Stmt stmt) {
                    started.add(stmt.getClass().getSimpleName());
                  }

                  @Override
                  public void stopStatement(Stmt stmt, long durationNanos) {}

                  @Override
                  public Map<String, StatementSummary> getStatementSummaries() {
                    return Map.of();
                  }
                })
            .build();

    assertEquals(ELEMENTS, scanAndCollect(ctx, someInBlock(), new ArrayAppendStmt(local(VALUE), OUT)));
    // Per element: the outer and inner block statements, and the inner break.
    assertEquals(2L * ELEMENTS.size(), started.stream().filter("BlockStmt"::equals).count());
    assertEquals(ELEMENTS.size(), started.stream().filter("BreakStmt"::equals).count());
  }

  @Test
  void aPendingBreakIsClearedAsWithoutTheSkip() {
    // A with body does not consume a break it leaves, so the block statement after it runs with
    // one pending; running it clears the break and lets the second plan block add its result.
    Block first =
        block(
            new MakeArrayStmt(0, OUT),
            new WithStmt(INPUT, List.of(), local(INPUT), block(new BreakStmt(1))),
            someInBlock());
    Block second = block(new ResultSetAddStmt(OUT));
    Evaluator evaluator = new Evaluator.Builder().withPolicy(plan(first, second)).build();

    RegoValue[] results = evaluator.evaluate(evalContext(), new RegoArray(ELEMENTS), new RegoObject());

    assertEquals(1, results.length);
  }

  @Test
  void aPreparedPlanKeepsTheAnalysisOfThePolicyItWasPreparedFrom() {
    // Analysed while empty, then given an effect: the append is missing only if the block is skipped.
    List<Stmt> body = new ArrayList<>();
    Policy policy = plan(block(new MakeArrayStmt(0, OUT), blockStmt(new Block(body)), new ResultSetAddStmt(OUT)));
    PreparedPlan prepared = new PreparedPlan.Builder().warmUp("p", new Evaluator.Builder().withPolicy(policy).build()).build();
    body.add(new ArrayAppendStmt(local(INPUT), OUT));
    // As after Engine.refresh(): the evaluator of another policy runs the plan prepared before it.
    Evaluator refreshed = new Evaluator.Builder().withPolicy(plan(block())).build();

    RegoValue[] results = refreshed.evaluate(prepared, evalContext(), new RegoString("x"), new RegoObject());

    assertEquals(1, results.length);
    assertEquals(List.of(), ((RegoArray) results[0]).getValues());
  }

  private static EvaluationContext evalContext() {
    return new EvaluationContext.Builder().withEntrypoint("p").build();
  }

  // Scans an input array with the given body, which appends to an array that is the result.
  private static List<RegoValue> scanAndCollect(EvaluationContext ctx, Stmt... body) {
    ScanStmt scan = new ScanStmt(INPUT, KEY, VALUE, block(body));
    Policy policy = plan(block(new MakeArrayStmt(0, OUT), scan, new ResultSetAddStmt(OUT)));
    Evaluator evaluator = new Evaluator.Builder().withPolicy(policy).build();

    RegoValue[] results = evaluator.evaluate(ctx, new RegoArray(ELEMENTS), new RegoObject());

    assertEquals(1, results.length);
    return ((RegoArray) results[0]).getValues();
  }
}
