package io.github.open_policy_agent.opa.ir;

import io.github.open_policy_agent.opa.ir.policy.Block;
import io.github.open_policy_agent.opa.ir.policy.Func;
import io.github.open_policy_agent.opa.ir.policy.Plan;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.ir.stmts.BlockStmt;
import io.github.open_policy_agent.opa.ir.stmts.BreakStmt;
import io.github.open_policy_agent.opa.ir.stmts.NotStmt;
import io.github.open_policy_agent.opa.ir.stmts.ScanStmt;
import io.github.open_policy_agent.opa.ir.stmts.Stmt;
import io.github.open_policy_agent.opa.ir.stmts.WithStmt;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Finds the block statements that change nothing: each of their blocks ends, through breaks and
 * nested block statements alone, without leaving a break pending past the statement. OPA's planner
 * emits one for every {@code some x in xs}, as {@code BlockStmt{BlockStmt{Break 1}; Break 1}}, so
 * skipping them saves two nested blocks per element.
 *
 * <p>The outcome of a block is worked out as {@link Evaluator} runs it, starting with no break
 * pending. Any statement other than a break, a nop or another such block statement makes the
 * outcome unknown, so the analysis can only keep a block statement, never skip one that does
 * something.
 */
final class NoEffectBlocks {

  // The block's outcome depends on more than breaks, so it must run.
  private static final int UNKNOWN = Integer.MIN_VALUE;
  // The block statement ran to its end, leaving no break pending.
  private static final int COMPLETES = Integer.MIN_VALUE + 1;

  private NoEffectBlocks() {}

  /** The block statements of the policy that have no effect, compared by identity. */
  static Set<BlockStmt> find(Policy policy) {
    final Set<BlockStmt> found = Collections.newSetFromMap(new IdentityHashMap<>());
    if (policy.getFuncs() != null && policy.getFuncs().getFuncs() != null) {
      for (Func func : policy.getFuncs().getFuncs()) {
        if (func != null) {
          visitBlocks(func.getBlocks(), found);
        }
      }
    }
    if (policy.getPlans() != null && policy.getPlans().getPlans() != null) {
      for (Plan plan : policy.getPlans().getPlans()) {
        if (plan != null) {
          visitBlocks(plan.getBlocks(), found);
        }
      }
    }
    return found;
  }

  private static void visitBlocks(List<Block> blocks, Set<BlockStmt> found) {
    if (blocks == null) {
      return;
    }
    for (Block block : blocks) {
      visitBlock(block, found);
    }
  }

  private static void visitBlock(Block block, Set<BlockStmt> found) {
    if (block == null || block.getStmts() == null) {
      return;
    }
    for (Stmt stmt : block.getStmts()) {
      if (stmt instanceof BlockStmt) {
        final BlockStmt blockStmt = (BlockStmt) stmt;
        if (outcome(blockStmt) == COMPLETES) {
          found.add(blockStmt);
        } else {
          visitBlocks(blockStmt.getBlocks(), found);
        }
      } else if (stmt instanceof ScanStmt) {
        visitBlock(((ScanStmt) stmt).getBlock(), found);
      } else if (stmt instanceof NotStmt) {
        visitBlock(((NotStmt) stmt).getBlock(), found);
      } else if (stmt instanceof WithStmt) {
        visitBlock(((WithStmt) stmt).getBlock(), found);
      }
    }
  }

  /**
   * What running the block statement does, as in the evaluator's BLOCK case: {@link #COMPLETES},
   * {@link #UNKNOWN}, or the break target left (-1 for none) when it ends the enclosing block.
   */
  private static int outcome(BlockStmt stmt) {
    if (stmt.getBlocks() == null) {
      return COMPLETES;
    }
    for (Block block : stmt.getBlocks()) {
      if (block == null) {
        continue;
      }
      final int pending = breakLeft(block);
      if (pending == UNKNOWN) {
        return UNKNOWN;
      }
      if (pending >= 0) {
        // The evaluator takes one level off the break and ends the enclosing block.
        return pending - 1;
      }
    }
    return COMPLETES;
  }

  /** The break target the block leaves (-1 for none), or {@link #UNKNOWN}. */
  private static int breakLeft(Block block) {
    if (block.getStmts() == null) {
      return UNKNOWN;
    }
    for (Stmt stmt : block.getStmts()) {
      if (stmt == null || stmt.getType() == Stmt.StmtType.NOP) {
        continue;
      }
      if (stmt.getType() == Stmt.StmtType.BREAK) {
        final int index = ((BreakStmt) stmt).getIndex();
        // Break 0 fails the block without a break; Break n leaves n - 1 for the blocks around it.
        return index < 0 ? UNKNOWN : index - 1;
      }
      if (stmt.getType() != Stmt.StmtType.BLOCK) {
        return UNKNOWN;
      }
      final int outcome = outcome((BlockStmt) stmt);
      if (outcome != COMPLETES) {
        return outcome;
      }
    }
    return -1;
  }
}
