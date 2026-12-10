package io.github.open_policy_agent.opa.bundle;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Verification tests against bundles produced by the real {@code opa build --signing-key} — so the
 * signatures, the canonical file digests, and the JWS encodings are all OPA's own, not this SDK's
 * idea of them.
 *
 * <p>The fixtures under {@code src/test/resources/bundle/signing} were generated with OPA 1.19.0
 * over a bundle containing a Rego policy, a root and a nested {@code data.json} with
 * parity-sensitive values (a trailing-zero decimal, a number wider than {@code long}, HTML-escapable
 * characters, and out-of-order object keys), and a non-bundle {@code README.txt}.
 */
class SignedBundleTest {

  private static final String HMAC_SECRET = "mysecret";

  /** Every algorithm OPA can sign a bundle with, paired with its fixture and verification key. */
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "RS256, signed-rs256.tar.gz, rsa.pub, write",
    "ES256, signed-es256.tar.gz, ec256.pub, ",
    "ES512, signed-es512.tar.gz, ec521.pub, ",
    "PS256, signed-ps256.tar.gz, rsa.pub, ",
  })
  void verifiesBundlesSignedByOpa(String algorithm, String fixture, String keyFile, String scope)
      throws IOException {
    KeyConfig key = new KeyConfig().setAlgorithm(algorithm).setKey(resourceAsString(keyFile));
    SigningConfig signing = new SigningConfig().setKeyid("default").setScope(scope);

    Store store = new InMem();
    Bundle bundle =
        new TarballBundleLoader("test", resource(fixture))
            .withSignatureVerification(signing, Map.of("default", key))
            .load(store);

    assertNotNull(bundle.irPolicy);
    assertNotNull(store.currentData().getProperty("nested"));
  }

  @Test
  void verifiesHmacSignedBundle() throws IOException {
    KeyConfig key = new KeyConfig().setAlgorithm("HS256").setKey(HMAC_SECRET);

    Store store = new InMem();
    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-hs256.tar.gz"))
            .withSignatureVerification(
                new SigningConfig().setKeyid("default"), Map.of("default", key))
            .load(store);

    assertNotNull(bundle.irPolicy);
  }

  /** With no {@code signing.keyid}, the key is selected by the JWS {@code kid} header. */
  @Test
  void selectsKeyByKidHeaderWhenKeyidUnset() throws IOException {
    Map<String, KeyConfig> keys =
        Map.of(
            "unused", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("wrong-rsa.pub")),
            "default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));

    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-nokid-noscope.tar.gz"))
            .withSignatureVerification(new SigningConfig(), keys)
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  /** A configured {@code keyid} overrides the JWS {@code kid} header, as in Go-OPA. */
  @Test
  void configuredKeyidOverridesKidHeader() throws IOException {
    Map<String, KeyConfig> keys =
        Map.of(
            "default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("wrong-rsa.pub")),
            "real", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));

    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-nokid-noscope.tar.gz"))
            .withSignatureVerification(new SigningConfig().setKeyid("real"), keys)
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  /**
   * Nested data files are signed under their full bundle-relative path ({@code roles/data.json}), so
   * verification must key on that path and the data must still land under the right prefix. Fixture
   * generated with {@code opa sign} and accepted by {@code opa build --verification-key}.
   */
  @Test
  void verifiesAndLoadsNestedDataFiles() throws IOException {
    Store store = new InMem();
    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-nested.tar.gz"))
            .withSignatureVerification(new SigningConfig().setKeyid("default"), rsaKeys())
            .load(store);

    assertNotNull(bundle.rego.get("policy.rego"));
    RegoObject data = store.currentData();
    assertNotNull(data.getProperty("top"));
    assertNotNull(((RegoObject) data.getProperty("roles")).getProperty("admin"));
    assertNotNull(((RegoObject) data.getProperty("teams")).getProperty("eng"));
  }

  /** Tampering with a nested data file must be caught, not just the root one. */
  @Test
  void rejectsTamperedNestedDataFile() throws IOException {
    byte[] tampered =
        replaceEntry(resource("signed-nested.tar.gz"), "roles/data.json", "{\"admin\":[\"mallory\"]}");

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", tampered)
                    .withSignatureVerification(new SigningConfig().setKeyid("default"), rsaKeys())
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("roles/data.json"), ex.getMessage());
  }

  /**
   * A {@code ./}-prefixed tar entry does not match its unprefixed signature name, and the bundle is
   * rejected. OPA rejects the same tarball with the same message ({@code file ./data.json not
   * included in bundle signature}), so this quirk of hand-rolled tarballs is matched, not smoothed
   * over — normalizing it away would accept a file set OPA does not.
   */
  @Test
  void rejectsDotSlashPrefixedEntriesLikeOpa() throws IOException {
    byte[] dotSlash =
        renameEntries(resource("signed-nested.tar.gz"), name -> name.equals(".signatures.json") ? name : "./" + name);

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", dotSlash)
                    .withSignatureVerification(new SigningConfig().setKeyid("default"), rsaKeys())
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("not included in bundle signature"), ex.getMessage());
  }

  /**
   * Proto-format bundles ({@code plan.pb} / {@code .manifest.pb}) are signed too, and both are
   * hashed as raw wire bytes — {@code IsStructuredDoc} is deliberately false for {@code
   * .manifest.pb}, so treating it as structured JSON would break the digest.
   */
  @Test
  void verifiesSignedProtoFormatBundle() throws IOException {
    Store store = new InMem();
    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-proto.tar.gz"))
            .withSignatureVerification(new SigningConfig().setKeyid("default"), rsaKeys())
            .load(store);

    assertNotNull(bundle.irPolicy);
    assertNotNull(bundle.manifest);
  }

  @Test
  void rejectsTamperedProtoManifest() throws IOException {
    byte[] tampered = replaceEntry(resource("signed-proto.tar.gz"), "/.manifest.pb", "garbage");

    assertThrows(
        BundleVerificationException.class,
        () ->
            new TarballBundleLoader("test", tampered)
                .withSignatureVerification(new SigningConfig().setKeyid("default"), rsaKeys())
                .load(new InMem()));
  }

  @Test
  void rejectsBundleSignedWithADifferentKey() throws IOException {
    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
                    .withSignatureVerification(
                        new SigningConfig().setKeyid("default").setScope("write"),
                        Map.of(
                            "default",
                            new KeyConfig()
                                .setAlgorithm("RS256")
                                .setKey(resourceAsString("wrong-rsa.pub"))))
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("signature is not valid"), ex.getMessage());
  }

  /**
   * A tampered file must be rejected even though the JWS itself is untouched — this is the digest
   * check doing its job.
   */
  @Test
  void rejectsTamperedPolicyFile() throws IOException {
    byte[] tampered =
        replaceEntry(
            resource("signed-rs256.tar.gz"), "/src/policy.rego", "package main\n\nallow := true\n");

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () -> loadRs256(tampered));

    assertTrue(ex.getMessage().contains("digest mismatch"), ex.getMessage());
  }

  /** Data files are hashed structurally, so a semantic change must still be caught. */
  @Test
  void rejectsTamperedDataFile() throws IOException {
    byte[] tampered = replaceEntry(resource("signed-rs256.tar.gz"), "/data.json", "{\"n\":2}");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(tampered));

    assertTrue(ex.getMessage().contains("digest mismatch"), ex.getMessage());
  }

  /**
   * Structured hashing is whitespace- and key-order-independent, so a reformatted-but-equivalent
   * {@code data.json} still verifies. This is the flip side of {@link #rejectsTamperedDataFile()}
   * and the reason data files cannot simply be hashed as raw bytes.
   *
   * <p>Verified against {@code opa build --verification-key}, which accepts this exact rewrite.
   */
  @Test
  void acceptsSemanticallyIdenticalReformattedData() throws IOException {
    // Whitespace and key order differ from the signed original; every number literal is kept
    // verbatim, since those are hashed as written (see rejectsTrailingZeroNormalizedNumber).
    String reformatted =
        "{\n"
            + "  \"nested\" : {\n"
            + "     \"a\" : [1, {\"y\":true,\n"
            + "  \"x\":null}],\n"
            + "     \"z\" : 1\n"
            + "  },\n"
            + "  \"roles\": {\"admin\":[\"alice\"]},\n"
            + "  \"esc\": \"a<b>&c\",\n"
            + "  \"big\"  :  12345678901234567890,\n"
            + "  \"n\":1.50\n"
            + "}\n";

    byte[] rewritten = replaceEntry(resource("signed-rs256.tar.gz"), "/data.json", reformatted);

    assertNotNull(loadRs256(rewritten).irPolicy);
  }

  /**
   * Numbers hash as their literal source text, so {@code 1.50} and {@code 1.5} are different
   * documents to the signature even though they are the same value. Go's {@code
   * json.Decoder.UseNumber} is what makes this so, and {@code opa build --verification-key} rejects
   * this rewrite with the same digest pair asserted here.
   */
  @Test
  void rejectsTrailingZeroNormalizedNumber() throws IOException {
    String original =
        new String(
            entryBytes(resource("signed-rs256.tar.gz"), "/data.json"), StandardCharsets.UTF_8);
    byte[] rewritten =
        replaceEntry(
            resource("signed-rs256.tar.gz"), "/data.json", original.replace("\"n\":1.50", "\"n\":1.5"));

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(rewritten));

    assertTrue(
        ex.getMessage()
            .contains(
                "want: 7757cd915a45928be3ac11739018d870e7a27a535c757ce6d90d25ae44e42a4c,"
                    + " got: 34de16f1a582e083ec01a748015c6716d006c8b8731efa87d1e9c3de6d7cdf63"),
        ex.getMessage());
  }

  @Test
  void rejectsBundleWithoutSignaturesFile() throws IOException {
    byte[] stripped = removeEntry(resource("signed-rs256.tar.gz"), "/.signatures.json");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(stripped));

    assertTrue(ex.getMessage().contains(".signatures.json"), ex.getMessage());
  }

  /** A file dropped from a signed bundle must be noticed, not silently tolerated. */
  @Test
  void rejectsBundleMissingASignedFile() throws IOException {
    byte[] stripped = removeEntry(resource("signed-rs256.tar.gz"), "/src/policy.rego");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(stripped));

    assertTrue(ex.getMessage().contains("not found in the bundle"), ex.getMessage());
    assertTrue(ex.getMessage().contains("src/policy.rego"), ex.getMessage());
  }

  /** An unsigned file smuggled into a signed bundle must be rejected. */
  @Test
  void rejectsUnsignedExtraFile() throws IOException {
    byte[] withExtra =
        addEntry(resource("signed-rs256.tar.gz"), "/extra/data.json", "{\"injected\":true}");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(withExtra));

    assertTrue(ex.getMessage().contains("not included in bundle signature"), ex.getMessage());
  }

  /**
   * A tarball may carry two entries with the same name; the second would win when unpacked. Both
   * must be verified, so the smuggled copy is caught as an unsigned extra file rather than
   * shadowing the signed one.
   */
  @Test
  void rejectsDuplicateEntrySmugglingUnsignedContent() throws IOException {
    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class, () -> loadRs256(resource("duplicate-entry.tar.gz")));

    assertTrue(ex.getMessage().contains("not included in bundle signature"), ex.getMessage());
  }

  @Test
  void excludedFilesSkipVerification() throws IOException {
    byte[] withExtra = addEntry(resource("signed-rs256.tar.gz"), "/notes.txt", "not signed");

    Bundle bundle =
        new TarballBundleLoader("test", withExtra)
            .withSignatureVerification(
                new SigningConfig()
                    .setKeyid("default")
                    .setScope("write")
                    .setExcludeFiles(List.of("notes.txt")),
                rsaKeys())
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  /** An excluded file's contents are not checked, even when the signature covers it. */
  @Test
  void excludedFileIsNotDigestChecked() throws IOException {
    byte[] tampered =
        replaceEntry(
            resource("signed-rs256.tar.gz"), "/src/policy.rego", "package main\n\nallow := true\n");

    Bundle bundle =
        new TarballBundleLoader("test", tampered)
            .withSignatureVerification(
                new SigningConfig()
                    .setKeyid("default")
                    .setScope("write")
                    .setExcludeFiles(List.of("src/*.rego")),
                rsaKeys())
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  @Test
  void rejectsScopeMismatch() throws IOException {
    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
                    .withSignatureVerification(
                        new SigningConfig().setKeyid("default").setScope("read"), rsaKeys())
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("scope mismatch"), ex.getMessage());
  }

  /** A bundle signed with a scope must not verify when no scope is expected. */
  @Test
  void rejectsUnexpectedScope() throws IOException {
    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
                    .withSignatureVerification(
                        new SigningConfig().setKeyid("default"), rsaKeys())
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("scope mismatch"), ex.getMessage());
  }

  /** A bundle's {@code signing.scope} takes precedence over the key's own scope. */
  @Test
  void bundleScopeOverridesKeyScope() throws IOException {
    KeyConfig key =
        new KeyConfig()
            .setAlgorithm("RS256")
            .setKey(resourceAsString("rsa.pub"))
            .setScope("something-else");

    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
            .withSignatureVerification(
                new SigningConfig().setKeyid("default").setScope("write"), Map.of("default", key))
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  /** With no bundle scope configured, the key's scope is used. */
  @Test
  void fallsBackToKeyScope() throws IOException {
    KeyConfig key =
        new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")).setScope("write");

    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
            .withSignatureVerification(new SigningConfig().setKeyid("default"), Map.of("default", key))
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  @Test
  void rejectsUnknownKeyid() throws IOException {
    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
                    .withSignatureVerification(
                        new SigningConfig().setKeyid("nope"), rsaKeys())
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("not found in the keys config"), ex.getMessage());
  }

  /**
   * The key's configured algorithm decides how the signature is checked; the JWS {@code alg} header
   * is not trusted. Verifying an RSA-signed bundle with an HMAC key config must fail rather than
   * silently follow the header back to RSA.
   */
  @Test
  void doesNotTrustTheJwsAlgHeader() throws IOException {
    KeyConfig hmacKey = new KeyConfig().setAlgorithm("HS256").setKey("mysecret");

    assertThrows(
        BundleVerificationException.class,
        () ->
            new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
                .withSignatureVerification(
                    new SigningConfig().setKeyid("default").setScope("write"),
                    Map.of("default", hmacKey))
                .load(new InMem()));
  }

  // ---------------------------------------------------------------------------------------------
  // The four rows of OPA's signature-verification matrix
  // (https://www.openpolicyagent.org/docs/management-bundles#signature-verification)
  // ---------------------------------------------------------------------------------------------

  /** Row 1: no signatures file, verification not configured — nothing to check. */
  @Test
  void row1_unsignedBundleWithoutConfig_loads() throws IOException {
    Bundle bundle = new TarballBundleLoader("test", resource("unsigned.tar.gz")).load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  /** Row 2: no signatures file but verification configured — fail. */
  @Test
  void row2_unsignedBundleWithSigningConfig_fails() throws IOException {
    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resource("unsigned.tar.gz"))
                    .withSignatureVerification(new SigningConfig().setKeyid("default"), rsaKeys())
                    .load(new InMem()));

    assertTrue(ex.getMessage().contains("must be signed"), ex.getMessage());
  }

  /**
   * Row 3: a signatures file is present but verification is not configured — fail, rather than
   * loading the bundle and ignoring the signature it carries. OPA reports "verification key not
   * provided" for this case; confirmed against `opa build` on a signed directory with no
   * --verification-key.
   */
  @Test
  void row3_signedBundleWithoutAnyConfig_fails() throws IOException {
    Store store = new InMem();

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () -> new TarballBundleLoader("test", resource("signed-rs256.tar.gz")).load(store));

    assertTrue(ex.getMessage().contains("no verification key is configured"), ex.getMessage());
    assertTrue(store.getBundles().isEmpty(), "nothing may be stored for an unchecked signed bundle");
  }

  /** Row 4: both present — the outcome is whatever the verification steps decide. */
  @Test
  void row4_signedBundleWithConfig_verifies() throws IOException {
    assertNotNull(loadRs256(resource("signed-rs256.tar.gz")).irPolicy);
  }

  /**
   * Global {@code keys} with no per-bundle {@code signing} block still verifies a signed bundle,
   * selecting the key by the JWS {@code kid} header. Go synthesizes a verification config from the
   * keys alone in exactly this case.
   */
  @Test
  void globalKeysAloneVerifyASignedBundle() throws IOException {
    Map<String, KeyConfig> keys =
        Map.of("default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));

    Bundle bundle =
        new TarballBundleLoader("test", resource("signed-nokid-noscope.tar.gz"))
            .withSignatureVerification(null, keys)
            .load(new InMem());

    assertNotNull(bundle.irPolicy);
  }

  /** ...and a tampered bundle is still caught on that path. */
  @Test
  void globalKeysAloneRejectTamperedBundle() throws IOException {
    byte[] tampered =
        replaceEntry(
            resource("signed-nokid-noscope.tar.gz"), "/src/policy.rego", "package main\n");

    assertThrows(
        BundleVerificationException.class,
        () ->
            new TarballBundleLoader("test", tampered)
                .withSignatureVerification(
                    null,
                    Map.of(
                        "default",
                        new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub"))))
                .load(new InMem()));
  }

  /**
   * Top-level keys without a {@code signing} block do not opt a bundle into verification, as in OPA
   * since v1.21.3 (GHSA-g2pf-6v5v-qcc8): an unsigned bundle loads, while a signed one is still
   * verified in full, with the key chosen by the JWS {@code kid} header.
   */
  @Test
  void globalKeysAloneVerifyASignatureWithoutRequiringOne() throws IOException {
    Map<String, KeyConfig> keys =
        Map.of("default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));
    byte[] tampered = replaceEntry(resource("signed-nokid-noscope.tar.gz"), "/data.json", "{\"tampered\":true}");

    assertNotNull(
        new TarballBundleLoader("test", resource("unsigned.tar.gz"))
            .withSignatureVerification(null, keys)
            .load(new InMem()));
    assertThrows(
        BundleVerificationException.class,
        () ->
            new TarballBundleLoader("test", tampered)
                .withSignatureVerification(null, keys)
                .load(new InMem()));
  }

  /**
   * Deleting {@code .signatures.json} from a signed bundle must not turn it into an acceptable
   * unsigned one when a {@code signing} block requires a signature, even one that names no {@code
   * keyid} and relies on the JWS {@code kid} header. OPA before v1.21.3 accepted this bundle
   * (GHSA-g2pf-6v5v-qcc8).
   */
  @Test
  void strippingTheSignaturesFileIsRejectedBySigningBlockWithoutKeyid() throws IOException {
    byte[] stripped = removeEntry(resource("signed-nokid-noscope.tar.gz"), "/.signatures.json");
    Map<String, KeyConfig> keys =
        Map.of("default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));

    // A signing block that names no keyid, relying on the JWS 'kid' header.
    BundleVerificationException withBlock =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", stripped)
                    .withSignatureVerification(new SigningConfig(), keys)
                    .load(new InMem()));
    assertTrue(withBlock.getMessage().contains("must be signed"), withBlock.getMessage());
  }

  /** The same strip, through the discovery entry point; with keys alone it is just unsigned. */
  @Test
  void strippingTheSignaturesFileIsRejectedBySignedTarball() throws IOException {
    byte[] stripped = removeEntry(resource("signed-nokid-noscope.tar.gz"), "/.signatures.json");
    Map<String, KeyConfig> keys =
        Map.of("default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));

    assertThrows(
        BundleVerificationException.class,
        () -> SignedTarball.verify(stripped, new SigningConfig(), keys, 10_000_000L));
    SignedTarball.verify(stripped, null, keys, 10_000_000L);
  }

  /** SignedTarball returns the files it verified, by bundle path and without the signatures file. */
  @Test
  void signedTarballReturnsTheVerifiedFiles() throws IOException {
    byte[] tarball = resource("signed-hs256.tar.gz");

    Map<String, byte[]> files =
        SignedTarball.verify(tarball, new SigningConfig().setKeyid("default"), hmacKeys(), 10_000_000L);

    assertEquals(List.of("data.json", "src/policy.rego", "plan.json", ".manifest"), List.copyOf(files.keySet()));
    assertArrayEquals(entryBytes(tarball, "/data.json"), files.get("data.json"));
  }

  @Test
  void rejectsUnsupportedSignaturePlugin() throws IOException {
    byte[] rewritten =
        replaceEntry(
            resource("signed-rs256.tar.gz"),
            "/.signatures.json",
            "{\"signatures\":[\"a.b.c\"],\"plugin\":\"custom\"}");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(rewritten));

    assertTrue(ex.getMessage().contains("not supported by this SDK"), ex.getMessage());
  }

  @Test
  void rejectsMultipleSignatures() throws IOException {
    byte[] rewritten =
        replaceEntry(
            resource("signed-rs256.tar.gz"),
            "/.signatures.json",
            "{\"signatures\":[\"a.b.c\",\"d.e.f\"]}");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(rewritten));

    assertTrue(ex.getMessage().contains("multiple JWTs not supported"), ex.getMessage());
  }

  @Test
  void rejectsEmptySignaturesList() throws IOException {
    byte[] rewritten =
        replaceEntry(resource("signed-rs256.tar.gz"), "/.signatures.json", "{\"signatures\":[]}");

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadRs256(rewritten));

    assertTrue(ex.getMessage().contains("missing JWT"), ex.getMessage());
  }

  /** Nothing may reach the store when verification fails. */
  @Test
  void failedVerificationWritesNothingToTheStore() throws IOException {
    byte[] tampered = replaceEntry(resource("signed-rs256.tar.gz"), "/data.json", "{\"n\":2}");

    Store store = new InMem();
    assertThrows(
        BundleVerificationException.class,
        () ->
            new TarballBundleLoader("test", tampered)
                .withSignatureVerification(
                    new SigningConfig().setKeyid("default").setScope("write"), rsaKeys())
                .load(store));

    assertTrue(store.getBundles().isEmpty());
  }

  // -----------------------------------------------------------------------------------------
  // Helpers
  /**
   * OPA v1.22.0 hashes {@code data.yml} as a structured document, like {@code data.yaml}
   * (opa#9302), and a file merely named like {@code foosignatures.json} as raw bytes (opa#9300). The
   * fixture was signed with OPA v1.22.4's bundle API the way {@code opa sign} does, with HS256.
   */
  @Test
  void verifiesBundleSignedWithDataYmlAndASignaturesLikeFile() {
    assertNotNull(loadHs256(resource("signed-hs256-data-yml.tar.gz")).irPolicy);
  }

  /** A structured file is hashed by value, so reformatting {@code data.yml} keeps it verified. */
  @Test
  void dataYmlIsHashedByValueRatherThanBytes() throws IOException {
    byte[] signed = resource("signed-hs256-data-yml.tar.gz");
    byte[] reformatted =
        replaceEntry(signed, "/roles/data.yml", "enabled: true\nlimit: 1.5\nadmins: [alice, bob]\n");
    byte[] changed =
        replaceEntry(signed, "/roles/data.yml", "admins:\n  - alice\n  - mallory\nlimit: 1.50\nenabled: true\n");

    assertNotNull(loadHs256(reformatted).irPolicy);
    BundleVerificationException ex = assertThrows(BundleVerificationException.class, () -> loadHs256(changed));
    assertTrue(ex.getMessage().contains("roles/data.yml"), ex.getMessage());
  }

  /** As in OPA, the signatures file is found by its base name under any directory (opa#9300). */
  @Test
  void findsTheSignaturesFileUnderADirectory() throws IOException {
    byte[] moved =
        renameEntries(
            resource("signed-hs256.tar.gz"),
            name -> name.equals("/.signatures.json") ? "/sub/.signatures.json" : name);

    assertNotNull(loadHs256(moved).irPolicy);
    SignedTarball.verify(moved, new SigningConfig().setKeyid("default"), hmacKeys(), 10_000_000L);
  }

  /**
   * The key's algorithm must be one of the exact names Go accepts: no case folding, and no digest
   * sizes such as {@code RS1} that the JDK would otherwise verify with SHA-1.
   */
  @ParameterizedTest
  @CsvSource({"rs256", "RS1", "RS"})
  void rejectsAlgorithmNamesGoDoesNotAccept(String algorithm) {
    Map<String, KeyConfig> keys =
        Map.of("default", new KeyConfig().setAlgorithm(algorithm).setKey(resourceAsString("rsa.pub")));

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resource("signed-rs256.tar.gz"))
                    .withSignatureVerification(new SigningConfig().setKeyid("default").setScope("write"), keys)
                    .load(new InMem()));
    assertTrue(ex.getMessage().contains("unsupported signature algorithm"), ex.getMessage());
  }

  /**
   * With verification skipped, as OPA's {@code WithSkipBundleVerification} does, the signatures
   * file is ignored: a signed bundle loads with no keys, a tampered one loads even with keys, and a
   * second signatures file is not an error.
   */
  @Test
  void skippingVerificationIgnoresTheSignaturesFile() throws IOException {
    byte[] signed = resource("signed-hs256.tar.gz");
    byte[] tampered = replaceEntry(signed, "/data.json", "{\"tampered\":true}");
    byte[] twice =
        addEntry(
            signed,
            "/sub/.signatures.json",
            new String(entryBytes(signed, "/.signatures.json"), StandardCharsets.UTF_8));

    assertNotNull(new TarballBundleLoader("test", signed).skipSignatureVerification().load(new InMem()).irPolicy);
    Store store = new InMem();
    new TarballBundleLoader("test", tampered)
        .withSignatureVerification(new SigningConfig().setKeyid("default"), hmacKeys())
        .skipSignatureVerification()
        .load(store);
    assertNotNull(store.currentData().getProperty("tampered"));
    assertNotNull(new TarballBundleLoader("test", twice).skipSignatureVerification().load(new InMem()).irPolicy);
  }

  /**
   * OPA treats a {@code .signatures.json} that declares no signature ({@code SignaturesConfig.isEmpty})
   * as no file at all, while an empty list of signatures is still a signature claim.
   */
  @Test
  void aSignaturesFileWithoutSignaturesCountsAsUnsigned() throws IOException {
    byte[] unsigned = resource("unsigned.tar.gz");
    byte[] empty = addEntry(unsigned, "/.signatures.json", "{}");
    byte[] nullSignatures = addEntry(unsigned, "/.signatures.json", "{\"signatures\":null,\"plugin\":\"\"}");
    byte[] emptyList = addEntry(unsigned, "/.signatures.json", "{\"signatures\":[]}");
    Map<String, KeyConfig> keys =
        Map.of("default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));

    assertNotNull(new TarballBundleLoader("test", empty).load(new InMem()).irPolicy);
    assertNotNull(
        new TarballBundleLoader("test", nullSignatures).withSignatureVerification(null, keys).load(new InMem()).irPolicy);
    BundleVerificationException required =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", empty)
                    .withSignatureVerification(new SigningConfig().setKeyid("default"), keys)
                    .load(new InMem()));
    assertTrue(required.getMessage().contains("must be signed"), required.getMessage());
    assertThrows(BundleVerificationException.class, () -> new TarballBundleLoader("test", emptyList).load(new InMem()));
  }

  /**
   * Go decodes {@code .signatures.json} and the JWT payload into structs, matching field names
   * case-insensitively, and reads only the first JSON value of {@code .signatures.json}.
   */
  @Test
  void readsSignatureFieldsAsGoDecodesThem() throws IOException {
    byte[] signed = resource("signed-hs256.tar.gz");
    String signatures = new String(entryBytes(signed, "/.signatures.json"), StandardCharsets.UTF_8);
    String[] token = jwt(signatures).split("\\.");
    String payload = new String(Base64.getUrlDecoder().decode(token[1]), StandardCharsets.UTF_8)
        .replace("\"files\"", "\"FILES\"")
        .replace("\"name\"", "\"Name\"");

    assertNotNull(loadHs256(replaceEntry(signed, "/.signatures.json", signatures.replace("\"signatures\"", "\"Signatures\""))).irPolicy);
    assertNotNull(loadHs256(replaceEntry(signed, "/.signatures.json", signatures + "\nnot json")).irPolicy);
    assertNotNull(loadHs256(withToken(signed, signHs256(token[0], base64Url(payload)))).irPolicy);
  }

  /** As in Go, the JWT header is only read for its "kid" when no keyid is configured. */
  @Test
  void ignoresTheJwtHeaderWhenAKeyidIsConfigured() throws IOException {
    byte[] signed = resource("signed-hs256.tar.gz");
    String[] token = jwt(new String(entryBytes(signed, "/.signatures.json"), StandardCharsets.UTF_8)).split("\\.");

    assertNotNull(loadHs256(withToken(signed, signHs256(base64Url("not json"), token[1]))).irPolicy);
  }

  /**
   * Go decodes the JWT payload into a typed struct and reads "kid" with HeaderGetString, so a field
   * of the wrong type fails verification rather than being converted.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"alg\":\"HS256\",\"kid\":123}|                                        | kid is not a string",
        "{\"alg\":\"HS256\",\"kid\":\"default\"}| \"scope\":5                           | scope must be a string",
        "{\"alg\":\"HS256\",\"kid\":\"default\"}| \"iat\":1.5                           | iat must be an integer",
        "{\"alg\":\"HS256\",\"kid\":\"default\"}| \"files\":{\"a\":{\"name\":\"data.json\"}} | files must be an array",
      })
  void rejectsSignatureFieldsOfTheWrongType(String header, String extraClaim, String problem) throws IOException {
    byte[] signed = resource("signed-hs256.tar.gz");
    String[] token = jwt(new String(entryBytes(signed, "/.signatures.json"), StandardCharsets.UTF_8)).split("\\.");
    String payload = new String(Base64.getUrlDecoder().decode(token[1]), StandardCharsets.UTF_8);
    if (extraClaim != null) {
      // Appended, since the last of duplicate members wins, in Go as here.
      payload = payload.substring(0, payload.lastIndexOf('}')) + "," + extraClaim + "}";
    }
    byte[] resigned = withToken(signed, signHs256(base64Url(header), base64Url(payload)));

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                new TarballBundleLoader("test", resigned)
                    .withSignatureVerification(new SigningConfig(), hmacKeys())
                    .load(new InMem()));
    assertTrue(ex.getMessage().contains(problem), ex.getMessage());
  }

  /** JWT segments are base64url without padding, as Go's RawURLEncoding requires. */
  @Test
  void rejectsPaddedJwtSegments() throws IOException {
    byte[] signed = resource("signed-hs256.tar.gz");
    String token = jwt(new String(entryBytes(signed, "/.signatures.json"), StandardCharsets.UTF_8));

    BundleVerificationException ex =
        assertThrows(BundleVerificationException.class, () -> loadHs256(withToken(signed, token + "=")));
    assertTrue(ex.getMessage().contains("padding is not allowed"), ex.getMessage());
  }

  /** A null exclude_files entry, as an empty YAML list item reads, is Go's "": it matches nothing. */
  @Test
  void aNullExcludePatternMatchesNothing() {
    SigningConfig signing = new SigningConfig().setKeyid("default").setExcludeFiles(java.util.Arrays.asList((String) null));

    assertNotNull(
        new TarballBundleLoader("test", resource("signed-hs256.tar.gz"))
            .withSignatureVerification(signing, hmacKeys())
            .load(new InMem())
            .irPolicy);
  }

  /** OPA's tarball loader reads only regular files, so a symlink is neither verified nor loaded. */
  @Test
  void ignoresTarEntriesThatAreNotRegularFiles() throws IOException {
    byte[] signedWithLink = appendSymlink(resource("signed-hs256.tar.gz"), "/link.json", "data.json");
    byte[] unsignedWithLinkedData = appendSymlink(resource("unsigned.tar.gz"), "/roles/data.json", "../data.json");

    assertNotNull(loadHs256(signedWithLink).irPolicy);
    SignedTarball.verify(signedWithLink, new SigningConfig().setKeyid("default"), hmacKeys(), 10_000_000L);
    assertNotNull(new TarballBundleLoader("test", unsignedWithLinkedData).load(new InMem()).irPolicy);
  }

  /** A bundle carrying two signatures files is rejected, as OPA rejects it (opa#9300). */
  @Test
  void rejectsASecondSignaturesFile() throws IOException {
    byte[] signed = resource("signed-hs256.tar.gz");
    byte[] twice =
        addEntry(
            signed,
            "/sub/.signatures.json",
            new String(entryBytes(signed, "/.signatures.json"), StandardCharsets.UTF_8));

    assertMultipleSignaturesFiles(() -> loadHs256(twice));
    assertMultipleSignaturesFiles(() -> new TarballBundleLoader("test", twice).load(new InMem()));
    assertMultipleSignaturesFiles(
        () -> SignedTarball.verify(twice, new SigningConfig().setKeyid("default"), hmacKeys(), 10_000_000L));
    // With nothing configured SignedTarball still reports both.
    assertMultipleSignaturesFiles(() -> SignedTarball.verify(twice, null, null, 10_000_000L));
  }

  private static void assertMultipleSignaturesFiles(org.junit.jupiter.api.function.Executable load) {
    String message = assertThrows(BundleVerificationException.class, load).getMessage();
    assertTrue(
        message.contains(
            "bundle contains multiple signatures files: \".signatures.json\" and \"sub/.signatures.json\""),
        message);
  }

  // -----------------------------------------------------------------------------------------

  private static String jwt(String signaturesJson) {
    return tools.jackson.databind.json.JsonMapper.shared().readTree(signaturesJson).path("signatures").get(0).asString();
  }

  private static byte[] withToken(byte[] tarball, String token) throws IOException {
    return replaceEntry(tarball, "/.signatures.json", "{\"signatures\":[\"" + token + "\"]}");
  }

  /** A compact JWS over {@code header.payload}, signed with the HS256 test secret. */
  private static String signHs256(String header, String payload) {
    try {
      javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
      mac.init(new javax.crypto.spec.SecretKeySpec(HMAC_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      byte[] signature = mac.doFinal((header + "." + payload).getBytes(StandardCharsets.US_ASCII));
      return header + "." + payload + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String base64Url(String text) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  private static Bundle loadHs256(byte[] tarball) {
    return new TarballBundleLoader("test", tarball)
        .withSignatureVerification(new SigningConfig().setKeyid("default"), hmacKeys())
        .load(new InMem());
  }

  private static Map<String, KeyConfig> hmacKeys() {
    return Map.of("default", new KeyConfig().setAlgorithm("HS256").setKey(HMAC_SECRET));
  }

  private static Bundle loadRs256(byte[] tarball) {
    return new TarballBundleLoader("test", tarball)
        .withSignatureVerification(
            new SigningConfig().setKeyid("default").setScope("write"), rsaKeys())
        .load(new InMem());
  }

  private static Map<String, KeyConfig> rsaKeys() {
    return Map.of(
        "default", new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub")));
  }

  private static byte[] resource(String name) {
    try (InputStream in =
        SignedBundleTest.class.getResourceAsStream("/bundle/signing/" + name)) {
      assertNotNull(in, "missing test fixture: " + name);
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String resourceAsString(String name) {
    return new String(resource(name), StandardCharsets.UTF_8);
  }

  private static byte[] entryBytes(byte[] tarball, String entryName) throws IOException {
    try (TarArchiveInputStream tarIn = openTar(tarball)) {
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        if (entry.getName().equals(entryName)) {
          return tarIn.readAllBytes();
        }
      }
    }
    throw new IllegalArgumentException("no such entry: " + entryName);
  }

  private static byte[] replaceEntry(byte[] tarball, String entryName, String content)
      throws IOException {
    return rewrite(tarball, entryName, content);
  }

  private static byte[] removeEntry(byte[] tarball, String entryName) throws IOException {
    return rewrite(tarball, entryName, null);
  }

  private static byte[] addEntry(byte[] tarball, String entryName, String content)
      throws IOException {
    byte[] unchanged = rewrite(tarball, null, null);
    return append(unchanged, entryName, content);
  }

  /**
   * Copy a tarball, replacing {@code target}'s content (or dropping it when {@code content} is
   * {@code null}). Passing a {@code null} target copies it verbatim.
   */
  private static byte[] rewrite(byte[] tarball, String target, String content) throws IOException {
    ByteArrayOutputStream byteOut = new ByteArrayOutputStream();
    try (TarArchiveInputStream tarIn = openTar(tarball);
        GZIPOutputStream gzipOut = new GZIPOutputStream(byteOut);
        TarArchiveOutputStream tarOut = new TarArchiveOutputStream(gzipOut)) {
      tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        byte[] bytes = tarIn.readAllBytes();
        if (entry.getName().equals(target)) {
          if (content == null) {
            continue;
          }
          bytes = content.getBytes(StandardCharsets.UTF_8);
        }
        writeEntry(tarOut, entry.getName(), bytes);
      }
      tarOut.finish();
    }
    return byteOut.toByteArray();
  }

  /** Copy a tarball, rewriting each entry's name through {@code rename}. */
  private static byte[] renameEntries(byte[] tarball, java.util.function.UnaryOperator<String> rename)
      throws IOException {
    ByteArrayOutputStream byteOut = new ByteArrayOutputStream();
    try (TarArchiveInputStream tarIn = openTar(tarball);
        GZIPOutputStream gzipOut = new GZIPOutputStream(byteOut);
        TarArchiveOutputStream tarOut = new TarArchiveOutputStream(gzipOut)) {
      tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        writeEntry(tarOut, rename.apply(entry.getName()), tarIn.readAllBytes());
      }
      tarOut.finish();
    }
    return byteOut.toByteArray();
  }

  private static byte[] append(byte[] tarball, String entryName, String content)
      throws IOException {
    ByteArrayOutputStream byteOut = new ByteArrayOutputStream();
    try (TarArchiveInputStream tarIn = openTar(tarball);
        GZIPOutputStream gzipOut = new GZIPOutputStream(byteOut);
        TarArchiveOutputStream tarOut = new TarArchiveOutputStream(gzipOut)) {
      tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        writeEntry(tarOut, entry.getName(), tarIn.readAllBytes());
      }
      writeEntry(tarOut, entryName, content.getBytes(StandardCharsets.UTF_8));
      tarOut.finish();
    }
    return byteOut.toByteArray();
  }

  private static byte[] appendSymlink(byte[] tarball, String entryName, String target) throws IOException {
    ByteArrayOutputStream byteOut = new ByteArrayOutputStream();
    try (TarArchiveInputStream tarIn = openTar(tarball);
        GZIPOutputStream gzipOut = new GZIPOutputStream(byteOut);
        TarArchiveOutputStream tarOut = new TarArchiveOutputStream(gzipOut)) {
      tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        writeEntry(tarOut, entry.getName(), tarIn.readAllBytes());
      }
      TarArchiveEntry link = new TarArchiveEntry(entryName, org.apache.commons.compress.archivers.tar.TarConstants.LF_SYMLINK);
      link.setLinkName(target);
      tarOut.putArchiveEntry(link);
      tarOut.closeArchiveEntry();
      tarOut.finish();
    }
    return byteOut.toByteArray();
  }

  private static void writeEntry(TarArchiveOutputStream tarOut, String name, byte[] bytes)
      throws IOException {
    TarArchiveEntry out = new TarArchiveEntry(name);
    out.setSize(bytes.length);
    tarOut.putArchiveEntry(out);
    tarOut.write(bytes);
    tarOut.closeArchiveEntry();
  }

  private static TarArchiveInputStream openTar(byte[] tarball) throws IOException {
    return new TarArchiveInputStream(
        new GZIPInputStream(new java.io.ByteArrayInputStream(tarball)), true);
  }

  /** Guards the fixture set itself: a stale or truncated fixture should fail loudly here. */
  @Test
  void fixturesContainTheExpectedEntries() throws IOException {
    String signatures =
        new String(
            entryBytes(resource("signed-rs256.tar.gz"), "/.signatures.json"),
            StandardCharsets.UTF_8);

    assertTrue(signatures.contains("\"signatures\""), signatures);
    assertNotNull(entryBytes(resource("signed-rs256.tar.gz"), "/src/policy.rego"));
    assertNotNull(entryBytes(resource("signed-rs256.tar.gz"), "/data.json"));
    assertNotNull(entryBytes(resource("signed-rs256.tar.gz"), "/plan.json"));
  }
}
