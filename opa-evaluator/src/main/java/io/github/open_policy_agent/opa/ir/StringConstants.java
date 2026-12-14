package io.github.open_policy_agent.opa.ir;

import io.github.open_policy_agent.opa.ast.types.RegoString;
import java.util.List;

/**
 * The string constants of one plan, wrapped once and then shared by every evaluation instead of
 * being wrapped again each time a statement reads one. A {@link RegoString} cannot be changed, so
 * sharing it is safe.
 */
final class StringConstants {

  private final RegoString[] values;

  StringConstants(List<String> staticStrings) {
    this.values = new RegoString[staticStrings.size()];
    for (int i = 0; i < values.length; i++) {
      values[i] = new RegoString(staticStrings.get(i));
    }
  }

  RegoString get(int index) {
    return values[index];
  }
}
