package io.github.open_policy_agent.opa.bundle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * Verifies a signed bundle: checks the JWS in {@code .signatures.json}, then checks every bundle
 * file against the digests that JWS attests to.
 *
 * <p>Mirrors OPA's {@code bundle.DefaultVerifier} plus the per-file checks {@code bundle.Reader}
 * performs while walking the tarball. The flow is:
 *
 * <ol>
 *   <li>{@link #verifySignatures} — parse {@code .signatures.json}, verify its single JWS against
 *       the configured key, check the {@code scope} claim, and return the signed file digests.
 *   <li>{@link #verifyFile} — for each file in the bundle, recompute its digest and compare, ticking
 *       it off the expected set.
 *   <li>{@link #checkAllFilesSeen} — fail if the signature named files the bundle did not contain.
 * </ol>
 *
 * <p>Instances are stateful (they track which signed files have been seen) and single-use per
 * bundle; they are not thread-safe.
 */
final class BundleVerifier {

  private static final JsonMapper MAPPER = JsonMapper.shared();

  /**
   * Go reads {@code .signatures.json} with {@code json.Decoder.Decode}, which takes the first JSON
   * value and ignores whatever follows; Jackson 3 rejects trailing tokens by default.
   */
  private static final ObjectReader SIGNATURES_READER =
      MAPPER.readerFor(JsonNode.class).without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final SigningConfig signing;
  private final Map<String, KeyConfig> keys;

  /** Signed files not yet matched against a bundle entry, keyed by bundle-relative path. */
  private final Map<String, FileInfo> pending = new LinkedHashMap<>();

  private boolean signaturesVerified;

  BundleVerifier(SigningConfig signing, Map<String, KeyConfig> keys) {
    this.signing = signing;
    this.keys = keys;
  }

  /** One file as it appeared in the tarball: its bundle-relative path and raw bytes. */
  static class BundleEntry {
    final String name;
    final byte[] content;

    BundleEntry(String name, byte[] content) {
      this.name = name;
      this.content = content;
    }
  }

  /**
   * Whether the supplied material enables verification at all.
   *
   * <p>Either a {@code signing} block or a non-empty {@code keys} map is enough, mirroring how Go
   * derives a bundle's verification config: an explicit block, or one synthesized from the global
   * keys when a bundle has no block of its own.
   *
   * <p>A signature is only <em>required</em> with a {@code signing} block: see {@link
   * #verifyBundle}.
   */
  static boolean verificationConfigured(SigningConfig signing, Map<String, KeyConfig> keys) {
    return signing != null || (keys != null && !keys.isEmpty());
  }

  /**
   * Apply OPA's <a
   * href="https://www.openpolicyagent.org/docs/management-bundles#signature-verification">signature
   * verification matrix</a> to a fully-extracted bundle, then verify every file against the signature.
   *
   * <p>This is the single decision point for every row, shared by every caller so the two loading
   * paths cannot drift apart:
   *
   * <ul>
   *   <li>unsigned, unconfigured — nothing to check
   *   <li>unsigned, with a {@code signing} block — fail, the bundle was required to be signed
   *   <li>unsigned, with only top-level {@code keys} — load it: as in OPA (v1.21.3+), keys alone do
   *       not opt a bundle into verification, so a signature is verified when present but not
   *       required. The plugins warn about such bundles at startup, as OPA does.
   *   <li>signed, unconfigured — fail, rather than ignore the signature the bundle carries
   *   <li>signed, configured — verify the JWS, the file set, and every digest
   * </ul>
   *
   * @param signaturesJson contents of {@code .signatures.json}, or {@code null} if absent
   * @param entries every other file in the bundle, in tarball order
   * @throws BundleVerificationException if verification is required and does not succeed
   */
  static void verifyBundle(
      SigningConfig signing,
      Map<String, KeyConfig> keys,
      byte[] signaturesJson,
      List<? extends BundleEntry> entries) {
    if (signaturesJson != null && isUnsigned(signaturesJson)) {
      signaturesJson = null;
    }
    boolean configured = verificationConfigured(signing, keys);

    if (signaturesJson != null && !configured) {
      throw new BundleVerificationException(
          "bundle contains "
              + SignatureHasher.SIGNATURES_FILE
              + " but no verification key is configured; add a top-level 'keys' entry (and"
              + " optionally a 'signing' block) so the signature can be checked");
    }
    if (!configured || (signaturesJson == null && signing == null)) {
      return;
    }

    BundleVerifier verifier = new BundleVerifier(signing, keys);
    verifier.verifySignatures(signaturesJson);
    for (BundleEntry entry : entries) {
      if (verifier.isExcluded(entry.name)) {
        // The signature may still list it; it is neither checked nor reported as missing.
        verifier.pending.remove(entry.name);
      } else {
        verifier.verifyFile(entry.name, entry.content);
      }
    }
    verifier.checkAllFilesSeen();
  }

  /**
   * Whether a {@code .signatures.json} declares no signature, which OPA treats as no file at all:
   * Go decodes it into {@code SignaturesConfig}, whose {@code isEmpty} holds when {@code signatures}
   * is absent or null and {@code plugin} is empty. Anything else, including a document Go would fail
   * to decode, is left for {@link #verifySignatures} to judge.
   */
  private static boolean isUnsigned(byte[] signaturesJson) {
    JsonNode root;
    try {
      root = SIGNATURES_READER.readValue(signaturesJson);
    } catch (JacksonException e) {
      return false;
    }
    if (root == null || root.isNull()) {
      return true;
    }
    if (!root.isObject()) {
      return false;
    }
    JsonNode plugin = field(root, "plugin");
    boolean noPlugin = plugin.isMissingNode() || plugin.isNull() || (plugin.isString() && plugin.asString().isEmpty());
    JsonNode signatures = field(root, "signatures");
    return noPlugin && (signatures.isMissingNode() || signatures.isNull());
  }

  /**
   * A field of a JSON object as Go's {@code encoding/json} decodes it into a struct: the name matches
   * case-insensitively, and the last matching member wins.
   */
  private static JsonNode field(JsonNode object, String name) {
    JsonNode found = MissingNode.getInstance();
    if (object != null && object.isObject()) {
      for (Map.Entry<String, JsonNode> member : object.properties()) {
        if (member.getKey().equalsIgnoreCase(name)) {
          found = member.getValue();
        }
      }
    }
    return found;
  }

  /**
   * A string field as Go decodes it into a {@code string}: absent or null is {@code ""}, and any
   * other non-string value is an error.
   */
  private static String string(JsonNode value, String name) {
    if (value.isMissingNode() || value.isNull()) {
      return "";
    }
    if (!value.isString()) {
      throw malformedPayload(name + " must be a string");
    }
    return value.asString();
  }

  private static BundleVerificationException malformedPayload(String problem) {
    return new BundleVerificationException(SignatureHasher.SIGNATURES_FILE + ": malformed signature: " + problem);
  }

  /** A single {@code files[]} entry of the signature payload. */
  private static final class FileInfo {
    private final String hash;
    private final String algorithm;

    FileInfo(String hash, String algorithm) {
      this.hash = hash;
      this.algorithm = algorithm;
    }
  }

  /**
   * Verify the bundle's {@code .signatures.json} and record the digests it attests to.
   *
   * @param signaturesJson the raw contents of {@code .signatures.json}, or {@code null} if the
   *     bundle did not contain one
   * @throws BundleVerificationException if the file is missing, malformed, or its signature does not
   *     verify
   */
  void verifySignatures(byte[] signaturesJson) {
    if (signaturesJson == null) {
      throw new BundleVerificationException(
          "bundle is missing " + SignatureHasher.SIGNATURES_FILE
              + " but signature verification is configured, so it must be signed");
    }

    JsonNode root;
    try {
      root = SIGNATURES_READER.readValue(signaturesJson);
    } catch (JacksonException e) {
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": not valid JSON: " + e.getMessage(), e);
    }

    JsonNode signatures = field(root, "signatures");
    if (!signatures.isArray() || signatures.isEmpty()) {
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": missing JWT (expected exactly one)");
    }
    if (signatures.size() > 1) {
      // OPA rejects multi-signature bundles rather than picking one, and so do we.
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": multiple JWTs not supported (expected exactly one)");
    }

    String plugin = string(field(root, "plugin"), "plugin");
    if (!plugin.isEmpty() && !"_default".equals(plugin)) {
      // Custom verifier plugins are a Go-OPA extension point with no SDK equivalent. Failing loudly
      // beats verifying with the default rules a bundle did not ask for.
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE
              + ": signature plugin '" + plugin + "' is not supported by this SDK");
    }

    JsonNode payload = verifyJwt(string(signatures.get(0), "signatures[0]"));

    JsonNode files = field(payload, "files");
    if (!files.isMissingNode() && !files.isNull() && !files.isArray()) {
      throw malformedPayload("files must be an array");
    }
    for (JsonNode file : files) {
      if (!file.isObject() && !file.isNull()) {
        throw malformedPayload("each files entry must be an object");
      }
      String name = string(field(file, "name"), "name");
      if (name.isEmpty()) {
        throw new BundleVerificationException(
            SignatureHasher.SIGNATURES_FILE + ": signature payload has a file entry with no name");
      }
      pending.put(
          name, new FileInfo(string(field(file, "hash"), "hash"), string(field(file, "algorithm"), "algorithm")));
    }
    signaturesVerified = true;
  }

  /**
   * Verify the compact JWS and return its decoded payload.
   *
   * <p>Key selection follows OPA: the configured {@code signing.keyid} wins, then the JWS {@code
   * kid} header, then the deprecated {@code keyid} payload claim. The <em>key's</em> configured
   * algorithm decides how the signature is checked — the JWS {@code alg} header is not trusted, so
   * a bundle cannot downgrade itself to {@code none} or swap RSA for HMAC.
   */
  private JsonNode verifyJwt(String token) {
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": malformed JWT (expected three dot-separated parts)");
    }

    // As in Go, the header is only read for its "kid" when no keyid is configured.
    String keyId = signing == null ? null : signing.getKeyid();
    if (isBlank(keyId)) {
      JsonNode kid = decodeJsonSegment(parts[0], "header").path("kid");
      if (!kid.isMissingNode() && !kid.isString()) {
        // jwsbb.HeaderGetString fails on a kid that is not a string, and so does OPA.
        throw new BundleVerificationException(
            SignatureHasher.SIGNATURES_FILE + ": failed to extract key ID from headers: kid is not a string");
      }
      keyId = kid.asString("");
    }
    JsonNode payload = decodeJsonSegment(parts[1], "payload");
    if (!payload.isObject()) {
      throw malformedPayload("expected an object");
    }
    // Go decodes the payload into DecodedSignature, so its fields must have their types.
    JsonNode issuedAt = field(payload, "iat");
    if (!issuedAt.isMissingNode() && !issuedAt.isNull() && !(issuedAt.isIntegralNumber() && issuedAt.canConvertToLong())) {
      throw malformedPayload("iat must be an integer");
    }
    string(field(payload, "iss"), "iss");
    if (isBlank(keyId)) {
      keyId = string(field(payload, "keyid"), "keyid");
    }
    if (isBlank(keyId)) {
      throw new BundleVerificationException(
          "verification key ID is empty: set bundles[_].signing.keyid, or sign the bundle with a"
              + " 'kid' JWT header");
    }

    KeyConfig keyConfig = keys == null ? null : keys.get(keyId);
    if (keyConfig == null) {
      throw new BundleVerificationException(
          "verification key corresponding to ID " + keyId + " not found in the keys config");
    }

    byte[] signature = decodeSegment(parts[2], "signature");
    byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
    JwsVerifier.verify(keyConfig.getAlgorithm(), keyConfig, signingInput, signature);

    // Scope: the bundle's signing.scope wins over the key's, matching OPA. Both unset means the
    // payload must carry no scope either.
    String expectedScope = signing == null ? null : signing.getScope();
    if (isBlank(expectedScope)) {
      expectedScope = keyConfig.getScope();
    }
    String actualScope = string(field(payload, "scope"), "scope");
    if (!nullToEmpty(expectedScope).equals(actualScope)) {
      throw new BundleVerificationException(
          "scope mismatch: bundle signature has scope '" + actualScope + "', expected '"
              + nullToEmpty(expectedScope) + "'");
    }

    return payload;
  }

  private JsonNode decodeJsonSegment(String segment, String what) {
    try {
      return MAPPER.readTree(decodeSegment(segment, what));
    } catch (JacksonException e) {
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": JWT " + what + " is not valid JSON", e);
    }
  }

  /** Go's {@code base64.RawURLEncoding}: no {@code =} padding, and line breaks are skipped. */
  private static byte[] decodeSegment(String segment, String what) {
    String compact = segment.replace("\r", "").replace("\n", "");
    if (compact.indexOf('=') >= 0) {
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": JWT " + what + " is not valid base64url (padding is not allowed)");
    }
    try {
      return Base64.getUrlDecoder().decode(compact);
    } catch (IllegalArgumentException e) {
      throw new BundleVerificationException(
          SignatureHasher.SIGNATURES_FILE + ": JWT " + what + " is not valid base64url", e);
    }
  }

  /**
   * Whether a bundle file is exempt from digest verification, per {@code signing.exclude_files}. A
   * null pattern, as YAML writes an empty list item, is Go's {@code ""}, which matches nothing.
   */
  boolean isExcluded(String path) {
    if (signing == null) {
      return false;
    }
    for (String pattern : signing.excludeFilesOrEmpty()) {
      if (pattern != null && GlobMatcher.matches(pattern, path)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Verify one bundle file against its signed digest.
   *
   * @param path the file's bundle-relative path, without a leading slash
   * @param content the file's raw bytes
   * @throws BundleVerificationException if the file is not covered by the signature or its digest
   *     does not match
   */
  void verifyFile(String path, byte[] content) {
    if (!signaturesVerified) {
      throw new IllegalStateException("verifySignatures must be called before verifyFile");
    }
    FileInfo expected = pending.remove(path);
    if (expected == null) {
      throw new BundleVerificationException("file " + path + " not included in bundle signature");
    }
    if (expected.algorithm == null || expected.algorithm.isEmpty()) {
      throw new BundleVerificationException("no hashing algorithm provided for file " + path);
    }

    byte[] actual = SignatureHasher.hash(path, content, expected.algorithm);
    byte[] want = SignatureHasher.fromHex(expected.hash);
    if (!MessageDigest.isEqual(want, actual)) {
      throw new BundleVerificationException(
          path + ": digest mismatch (want: " + expected.hash + ", got: "
              + SignatureHasher.toHex(actual) + ")");
    }
  }

  /**
   * Fail if the signature listed files the bundle did not contain — otherwise a file could be
   * silently dropped from a signed bundle without detection.
   */
  void checkAllFilesSeen() {
    if (!pending.isEmpty()) {
      List<String> missing = new ArrayList<>(pending.keySet());
      throw new BundleVerificationException(
          "file(s) " + missing + " specified in bundle signatures but not found in the bundle");
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isEmpty();
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }
}
