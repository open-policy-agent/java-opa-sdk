package io.github.open_policy_agent.opa.bundle;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A verification (or signing) key from the top-level {@code keys} block of the OPA configuration.
 *
 * <p>Mirrors Go-OPA's {@code keys.Config}. Keys are referenced by name from a bundle's {@code
 * signing.keyid}, or matched against the {@code kid} header of the bundle's signature JWS.
 *
 * <pre>{@code
 * keys:
 *   global_key:
 *     key: |
 *       -----BEGIN PUBLIC KEY-----
 *       ...
 *       -----END PUBLIC KEY-----
 *     algorithm: RS256
 *     scope: write
 * }</pre>
 */
public class KeyConfig {

  /** Algorithm assumed when a key does not name one, matching Go-OPA. */
  public static final String DEFAULT_ALGORITHM = "RS256";

  private String key;

  @JsonProperty("private_key")
  private String privateKey;

  private String algorithm = DEFAULT_ALGORITHM;

  private String scope;

  public String getKey() {
    return key;
  }

  /**
   * The verification key: a PEM-encoded public key or X.509 certificate for the asymmetric
   * algorithms, or the raw shared secret for {@code HS*}.
   *
   * <p>This is the key material itself, not a path to it — matching Go-OPA, whose {@code
   * ParseKeysConfig} also treats the configured value as a literal. (Only Go's {@code
   * --verification-key} CLI flag resolves a filesystem path, and this SDK has no equivalent flag.)
   * A public key can sit in the config as a YAML block scalar. {@code ${VAR}} interpolation suits
   * single-line values such as an HMAC secret: it is applied to the config text before the YAML is
   * parsed, so a multi-line PEM from an environment variable breaks the YAML.
   */
  public KeyConfig setKey(String key) {
    this.key = key;
    return this;
  }

  public String getPrivateKey() {
    return privateKey;
  }

  /**
   * PEM-encoded private key. Accepted so that a configuration shared with Go-OPA parses, but unused
   * by this SDK: bundle <em>signing</em> is not supported, only verification.
   */
  public KeyConfig setPrivateKey(String privateKey) {
    this.privateKey = privateKey;
    return this;
  }

  public String getAlgorithm() {
    return algorithm;
  }

  /**
   * JWS algorithm this key verifies with. Defaults to {@link #DEFAULT_ALGORITHM}, including when set
   * to {@code null} or empty (e.g. a bare {@code algorithm:} in YAML), as Go-OPA's {@code
   * validateAndInjectDefaults} does.
   */
  public KeyConfig setAlgorithm(String algorithm) {
    this.algorithm = algorithm == null || algorithm.isEmpty() ? DEFAULT_ALGORITHM : algorithm;
    return this;
  }

  public String getScope() {
    return scope;
  }

  /**
   * Scope this key is valid for. The signature payload's {@code scope} claim must equal it. A
   * bundle's {@code signing.scope} takes precedence when both are set.
   */
  public KeyConfig setScope(String scope) {
    this.scope = scope;
    return this;
  }

  @Override
  public String toString() {
    return "KeyConfig{algorithm='"
        + algorithm
        + "', scope='"
        + scope
        + "', key="
        + (key == null ? "null" : "<redacted>")
        + ", privateKey="
        + (privateKey == null ? "null" : "<redacted>")
        + '}';
  }
}
