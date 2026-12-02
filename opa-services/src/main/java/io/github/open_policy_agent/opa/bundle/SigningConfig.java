package io.github.open_policy_agent.opa.bundle;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Collections;
import java.util.List;

/**
 * Per-bundle signature verification settings — the {@code bundles[_].signing} block.
 *
 * <p>Mirrors Go-OPA's {@code bundle.VerificationConfig}. Present-but-empty is meaningful: a bundle
 * with a {@code signing} block is required to carry a {@code .signatures.json}, even if the block
 * names no key (in which case the key is chosen by the JWS {@code kid} header).
 *
 * <pre>{@code
 * bundles:
 *   authz:
 *     service: acmecorp
 *     resource: bundles/authz.tar.gz
 *     signing:
 *       keyid: global_key
 *       scope: write
 *       exclude_files:
 *         - README.md
 * }</pre>
 */
public class SigningConfig {

  private String keyid;

  private String scope;

  @JsonProperty("exclude_files")
  private List<String> excludeFiles;

  public String getKeyid() {
    return keyid;
  }

  /**
   * Name of the key (from the top-level {@code keys} block) to verify with. When unset, the key is
   * selected by the JWS {@code kid} header, falling back to the deprecated {@code keyid} payload
   * claim.
   */
  public SigningConfig setKeyid(String keyid) {
    this.keyid = keyid;
    return this;
  }

  public String getScope() {
    return scope;
  }

  /**
   * Required value of the signature payload's {@code scope} claim. Takes precedence over the
   * selected key's own {@link KeyConfig#setScope(String) scope}.
   */
  public SigningConfig setScope(String scope) {
    this.scope = scope;
    return this;
  }

  public List<String> getExcludeFiles() {
    return excludeFiles;
  }

  /**
   * Bundle-relative paths to skip during digest verification, as glob patterns (see {@link
   * GlobMatcher}). Excluded files need not appear in the signature, and their contents are not
   * checked — so excluding a {@code .rego} or {@code data.json} file means trusting it unverified.
   */
  public SigningConfig setExcludeFiles(List<String> excludeFiles) {
    this.excludeFiles = excludeFiles;
    return this;
  }

  /** Never-null view of {@link #getExcludeFiles()}. */
  List<String> excludeFilesOrEmpty() {
    return excludeFiles == null ? Collections.emptyList() : excludeFiles;
  }

  @Override
  public String toString() {
    return "SigningConfig{keyid='"
        + keyid
        + "', scope='"
        + scope
        + "', excludeFiles="
        + excludeFiles
        + '}';
  }
}
