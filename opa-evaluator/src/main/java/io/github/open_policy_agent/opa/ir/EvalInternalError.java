package io.github.open_policy_agent.opa.ir;

import io.github.open_policy_agent.opa.OpaException;

public class EvalInternalError extends OpaException {

  public EvalInternalError(String message) {
    super("eval_internal_error", message, null);
  }
}
