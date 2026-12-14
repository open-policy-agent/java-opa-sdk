package io.github.open_policy_agent.opa.ir;

import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Func;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.stmts.ArrayAppendStmt;
import io.github.open_policy_agent.opa.ir.stmts.AssignVarOnceStmt;
import io.github.open_policy_agent.opa.ir.stmts.AssignVarStmt;
import io.github.open_policy_agent.opa.ir.stmts.BlockStmt;
import io.github.open_policy_agent.opa.ir.stmts.CallDynamicStmt;
import io.github.open_policy_agent.opa.ir.stmts.CallStmt;
import io.github.open_policy_agent.opa.ir.stmts.DotStmt;
import io.github.open_policy_agent.opa.ir.stmts.EqualStmt;
import io.github.open_policy_agent.opa.ir.stmts.IsArrayStmt;
import io.github.open_policy_agent.opa.ir.stmts.IsDefinedStmt;
import io.github.open_policy_agent.opa.ir.stmts.IsObjectStmt;
import io.github.open_policy_agent.opa.ir.stmts.IsSetStmt;
import io.github.open_policy_agent.opa.ir.stmts.IsUndefinedStmt;
import io.github.open_policy_agent.opa.ir.stmts.LenStmt;
import io.github.open_policy_agent.opa.ir.stmts.NotEqualStmt;
import io.github.open_policy_agent.opa.ir.stmts.NotStmt;
import io.github.open_policy_agent.opa.ir.stmts.ObjectInsertOnceStmt;
import io.github.open_policy_agent.opa.ir.stmts.ObjectInsertStmt;
import io.github.open_policy_agent.opa.ir.stmts.ObjectMergeStmt;
import io.github.open_policy_agent.opa.ir.stmts.ResultSetAddStmt;
import io.github.open_policy_agent.opa.ir.stmts.ReturnLocalStmt;
import io.github.open_policy_agent.opa.ir.stmts.ScanStmt;
import io.github.open_policy_agent.opa.ir.stmts.SetAddStmt;
import io.github.open_policy_agent.opa.ir.stmts.Stmt;
import io.github.open_policy_agent.opa.ir.stmts.WithStmt;
import io.github.open_policy_agent.opa.ir.vals.LocalVal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Finds the scans whose key no statement uses, so the evaluator can skip making an index value for
 * every element: for {@code some x in xs}, OPA's planner copies the key into a local that nothing
 * reads.
 *
 * <p>A local is used when a statement other than a plain copy reads it, or when it is copied into a
 * used local. A copy out of a skipped key moves a stale value into a local nobody reads, so it has
 * no effect. Locals belong to one function or plan, so uses are collected per function and per
 * plan. A statement type this class does not know counts as using every local, so the analysis can
 * only keep a key, never drop one that is used.
 */
final class UnreadScanKeys {

  private UnreadScanKeys() {}

  /** The scans of the policy whose key is never read, compared by identity. */
  static Set<ScanStmt> find(Policy policy) {
    final Set<ScanStmt> unread = Collections.newSetFromMap(new IdentityHashMap<>());
    if (policy.getFuncs() != null && policy.getFuncs().getFuncs() != null) {
      for (Func func : policy.getFuncs().getFuncs()) {
        if (func != null) {
          collect(func.getBlocks(), unread);
        }
      }
    }
    if (policy.getPlans() != null && policy.getPlans().getPlans() != null) {
      for (Plan plan : policy.getPlans().getPlans()) {
        if (plan != null) {
          collect(plan.getBlocks(), unread);
        }
      }
    }
    return unread;
  }

  // One function or plan: every scan in it whose key is not among the locals it reads.
  private static void collect(List<Block> blocks, Set<ScanStmt> unread) {
    final Reads reads = new Reads();
    final List<ScanStmt> scans = new ArrayList<>();
    visitBlocks(blocks, reads, scans);
    if (reads.all) {
      return;
    }
    reads.propagateCopies();
    for (ScanStmt scan : scans) {
      if (scan.getKey() >= 0 && !reads.locals.get(scan.getKey())) {
        unread.add(scan);
      }
    }
  }

  private static void visitBlocks(List<Block> blocks, Reads reads, List<ScanStmt> scans) {
    if (blocks == null) {
      return;
    }
    for (Block block : blocks) {
      visitBlock(block, reads, scans);
    }
  }

  private static void visitBlock(Block block, Reads reads, List<ScanStmt> scans) {
    if (block == null || block.getStmts() == null) {
      return;
    }
    for (Stmt stmt : block.getStmts()) {
      if (stmt != null) {
        visit(stmt, reads, scans);
      }
    }
  }

  // Mirrors the reads of Evaluator.evaluateBlock, statement by statement.
  private static void visit(Stmt stmt, Reads reads, List<ScanStmt> scans) {
    if (stmt.getType() == null) {
      reads.all = true;
      return;
    }
    switch (stmt.getType()) {
      case ARRAY_APPEND: {
        ArrayAppendStmt s = (ArrayAppendStmt) stmt;
        reads.local(s.getArray());
        reads.operand(s.getValue());
        break;
      }
      case ASSIGN_VAR_ONCE: {
        AssignVarOnceStmt s = (AssignVarOnceStmt) stmt;
        reads.local(s.getTarget()); // compared with the new value
        reads.operand(s.getSource());
        break;
      }
      case ASSIGN_VAR: {
        AssignVarStmt s = (AssignVarStmt) stmt;
        if (s.getSource() != null && s.getSource().getValue() instanceof LocalVal) {
          reads.copy(((LocalVal) s.getSource().getValue()).getValue(), s.getTarget());
        }
        break;
      }
      case BLOCK:
        visitBlocks(((BlockStmt) stmt).getBlocks(), reads, scans);
        break;
      case CALL_DYNAMIC: {
        CallDynamicStmt s = (CallDynamicStmt) stmt;
        reads.operands(s.getPath());
        if (s.getArgs() != null) {
          for (Integer arg : s.getArgs()) {
            if (arg != null) {
              reads.local(arg);
            }
          }
        }
        break;
      }
      case CALL:
        reads.operands(((CallStmt) stmt).getArgs());
        break;
      case DOT: {
        DotStmt s = (DotStmt) stmt;
        reads.operand(s.getSource());
        reads.operand(s.getKey());
        break;
      }
      case EQUAL: {
        EqualStmt s = (EqualStmt) stmt;
        reads.operand(s.getA());
        reads.operand(s.getB());
        break;
      }
      case NOT_EQUAL: {
        NotEqualStmt s = (NotEqualStmt) stmt;
        reads.operand(s.getA());
        reads.operand(s.getB());
        break;
      }
      case IS_ARRAY:
        reads.operand(((IsArrayStmt) stmt).getSource());
        break;
      case IS_OBJECT:
        reads.operand(((IsObjectStmt) stmt).getSource());
        break;
      case IS_SET:
        reads.operand(((IsSetStmt) stmt).getSource());
        break;
      case IS_DEFINED:
        reads.local(((IsDefinedStmt) stmt).getSource());
        break;
      case IS_UNDEFINED:
        reads.local(((IsUndefinedStmt) stmt).getSource());
        break;
      case LEN:
        reads.operand(((LenStmt) stmt).getSource());
        break;
      case NOT:
        visitBlock(((NotStmt) stmt).getBlock(), reads, scans);
        break;
      case OBJECT_INSERT_ONCE: {
        ObjectInsertOnceStmt s = (ObjectInsertOnceStmt) stmt;
        reads.local(s.getObject());
        reads.operand(s.getKey());
        reads.operand(s.getValue());
        break;
      }
      case OBJECT_INSERT: {
        ObjectInsertStmt s = (ObjectInsertStmt) stmt;
        reads.local(s.getObject());
        reads.operand(s.getKey());
        reads.operand(s.getValue());
        break;
      }
      case OBJECT_MERGE: {
        ObjectMergeStmt s = (ObjectMergeStmt) stmt;
        reads.local(s.getA());
        reads.local(s.getB());
        break;
      }
      case RESULT_SET_ADD:
        reads.local(((ResultSetAddStmt) stmt).getValue());
        break;
      case RETURN_LOCAL:
        reads.local(((ReturnLocalStmt) stmt).getSource());
        break;
      case SCAN: {
        ScanStmt s = (ScanStmt) stmt;
        reads.local(s.getSource());
        scans.add(s);
        visitBlock(s.getBlock(), reads, scans);
        break;
      }
      case SET_ADD: {
        SetAddStmt s = (SetAddStmt) stmt;
        reads.local(s.getSet());
        reads.operand(s.getValue());
        break;
      }
      case WITH: {
        WithStmt s = (WithStmt) stmt;
        reads.local(s.getLocal()); // patched, then restored
        reads.operand(s.getValue());
        visitBlock(s.getBlock(), reads, scans);
        break;
      }
      // These only write a local, or touch none.
      case ASSIGN_INT:
      case BREAK:
      case MAKE_ARRAY:
      case MAKE_NULL:
      case MAKE_NUMBER_INT:
      case MAKE_NUMBER_REF:
      case MAKE_OBJECT:
      case MAKE_SET:
      case NOP:
      case RESET_LOCAL:
        break;
      default:
        reads.all = true;
        break;
    }
  }

  private static final class Reads {
    final BitSet locals = new BitSet();
    // Each pair is a copy from the first local into the second.
    final List<int[]> copies = new ArrayList<>();
    boolean all;

    void copy(int source, int target) {
      copies.add(new int[] {source, target});
    }

    // A copy into a used local uses its source, which can make another copy's target used.
    void propagateCopies() {
      boolean changed = true;
      while (changed) {
        changed = false;
        for (int[] copy : copies) {
          if (copy[1] >= 0 && locals.get(copy[1]) && copy[0] >= 0 && !locals.get(copy[0])) {
            locals.set(copy[0]);
            changed = true;
          }
        }
      }
    }

    void local(int index) {
      if (index >= 0) {
        locals.set(index);
      }
    }

    void operand(Operand operand) {
      if (operand != null && operand.getValue() instanceof LocalVal) {
        local(((LocalVal) operand.getValue()).getValue());
      }
    }

    void operands(List<Operand> operands) {
      if (operands != null) {
        for (Operand operand : operands) {
          operand(operand);
        }
      }
    }
  }
}
