package io.github.open_policy_agent.opa.bundle;

import io.github.open_policy_agent.opa.OpaException;

/**
 * Thrown when a signed bundle fails verification: a bad or missing JWS signature, a scope mismatch,
 * a file digest that does not match the signed manifest of digests, or a signed file that is
 * missing from (or an unsigned file that is present in) the bundle.
 *
 * <p>This is deliberately distinct from the {@link IllegalArgumentException}s the loaders throw for
 * malformed bundles, so callers can tell "this bundle is broken" apart from "this bundle is not
 * trusted".
 */
public class BundleVerificationException extends OpaException {

  public BundleVerificationException(String message) {
    super("opa_bundle_verification_error", message, null);
  }

  public BundleVerificationException(String message, Throwable cause) {
    super("opa_bundle_verification_error", message, cause);
  }
}
