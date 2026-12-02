package io.github.open_policy_agent.opa.plugins;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.github.open_policy_agent.opa.bundle.KeyConfig;
import io.github.open_policy_agent.opa.bundle.SigningConfig;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end signature verification through {@link BundlePlugin}: config validation at startup, and
 * activation succeeding or failing on a real OPA-signed bundle served over {@code file://}.
 */
class BundlePluginSigningTest {

  private Logger mockLogger;
  private Store store;
  private Config config;

  @BeforeEach
  void setUp() {
    mockLogger = mock(Logger.class);
    store = new InMem();
    config = new Config();
  }

  // -------------------------------------------------------------------------------------------
  // Validation
  // -------------------------------------------------------------------------------------------

  @Test
  void validate_signingWithKnownKeyid_returnsNoErrors() {
    configureBundle(new SigningConfig().setKeyid("global_key"));
    config.addKey("global_key", new KeyConfig().setKey("pem"));

    assertTrue(validate().isEmpty());
  }

  @Test
  void validate_signingWithUnknownKeyid_returnsError() {
    configureBundle(new SigningConfig().setKeyid("nope"));
    config.addKey("global_key", new KeyConfig().setKey("pem"));

    Set<String> errors = validate();

    assertTrue(
        errors.stream().anyMatch(e -> e.contains("signing.keyid 'nope' not found")),
        "expected unknown-keyid error, got: " + errors);
  }

  /** A signing block with no keys at all can never verify, so it fails at startup. */
  @Test
  void validate_signingWithNoKeysConfigured_returnsError() {
    configureBundle(new SigningConfig());

    Set<String> errors = validate();

    assertTrue(
        errors.stream().anyMatch(e -> e.contains("no verification keys are configured")),
        "expected missing-keys error, got: " + errors);
  }

  /** With keys present, an empty signing block is fine — the JWS {@code kid} selects the key. */
  @Test
  void validate_signingWithoutKeyidButWithKeys_returnsNoErrors() {
    configureBundle(new SigningConfig());
    config.addKey("global_key", new KeyConfig().setKey("pem"));

    assertTrue(validate().isEmpty());
  }

  /** Go validates the whole keys block at config-parse time; these mirror its two checks. */
  @Test
  void validate_keyWithUnsupportedAlgorithm_returnsError() {
    configureBundle(new SigningConfig().setKeyid("k"));
    config.addKey("k", new KeyConfig().setKey("pem").setAlgorithm("EdDSA"));

    Set<String> errors = validate();

    assertTrue(
        errors.stream().anyMatch(e -> e.contains("unsupported algorithm 'EdDSA'")),
        "expected unsupported-algorithm error, got: " + errors);
  }

  /** An entry with no body is Go's zero value, which has no key material: an error, not a crash. */
  @Test
  void validate_keyWithNoBody_returnsError() {
    configureBundle(null);
    config.addKey("k", null);

    Set<String> errors = validate();

    assertTrue(
        errors.stream().anyMatch(e -> e.contains("no keys provided for key ID 'k'")),
        "expected a missing-key error, got: " + errors);
  }

  /** A null algorithm falls back to the default rather than failing validation. */
  @Test
  void validate_keyWithNullAlgorithm_returnsNoErrors() {
    configureBundle(new SigningConfig().setKeyid("k"));
    config.addKey("k", new KeyConfig().setKey("pem").setAlgorithm(null));

    assertTrue(validate().isEmpty());
  }

  @Test
  void validate_keyWithNoMaterial_returnsError() {
    configureBundle(new SigningConfig().setKeyid("k"));
    config.addKey("k", new KeyConfig());

    Set<String> errors = validate();

    assertTrue(
        errors.stream().anyMatch(e -> e.contains("no keys provided for key ID 'k'")),
        "expected missing-key-material error, got: " + errors);
  }

  /** Keys are validated even when no bundle references them, as in Go. */
  @Test
  void validate_unreferencedBadKey_returnsError() {
    configureBundle(null);
    config.addKey("unused", new KeyConfig().setKey("pem").setAlgorithm("bogus"));

    assertTrue(validate().stream().anyMatch(e -> e.contains("unsupported algorithm")));
  }

  @Test
  void validate_noSigningBlock_returnsNoErrors() {
    configureBundle(null);

    assertTrue(validate().isEmpty());
  }

  // -------------------------------------------------------------------------------------------
  // Activation
  // -------------------------------------------------------------------------------------------

  @Test
  void activation_succeedsForCorrectlySignedBundle(@TempDir Path tempDir) throws Exception {
    serveBundle(tempDir, resource("signed-rs256.tar.gz"));
    configureBundle(new SigningConfig().setKeyid("default").setScope("write"));
    config.addKey("default", rsaKey());

    startPlugin();

    verify(mockLogger, atLeastOnce()).info(eq("All bundles initially activated"));
    assertNotNull(store.getBundles().get("test-bundle"));
  }

  @Test
  void activation_failsForTamperedBundle(@TempDir Path tempDir) throws Exception {
    serveBundle(tempDir, tamper(resource("signed-rs256.tar.gz")));
    configureBundle(new SigningConfig().setKeyid("default").setScope("write"));
    config.addKey("default", rsaKey());

    startPlugin();

    verify(mockLogger, never()).info(eq("All bundles initially activated"));
    assertFailedWith("digest mismatch");
    assertTrue(store.getBundles().isEmpty(), "a bundle that failed verification must not activate");
  }

  /** A signing config with no {@code .signatures.json} in the bundle must fail, per OPA. */
  @Test
  void activation_failsForUnsignedBundleWhenSigningConfigured(@TempDir Path tempDir)
      throws Exception {
    serveBundle(tempDir, resource("unsigned.tar.gz"));
    configureBundle(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    startPlugin();

    verify(mockLogger, never()).info(eq("All bundles initially activated"));
    assertTrue(store.getBundles().isEmpty());
    assertFailedWith("must be signed");
  }

  /**
   * A signed bundle with no keys and no signing block must not activate: ignoring the signature it
   * carries would silently drop the security signal. Matches OPA's "verification key not provided".
   */
  @Test
  void activation_failsForSignedBundleWithNoVerificationConfig(@TempDir Path tempDir)
      throws Exception {
    serveBundle(tempDir, resource("signed-rs256.tar.gz"));
    configureBundle(null);

    startPlugin();

    verify(mockLogger, never()).info(eq("All bundles initially activated"));
    assertTrue(store.getBundles().isEmpty());
    assertFailedWith("no verification key is configured");
  }

  /** Global keys with no per-bundle signing block still verify a signed bundle, via the kid header. */
  @Test
  void activation_verifiesSignedBundleFromGlobalKeysAlone(@TempDir Path tempDir) throws Exception {
    serveBundle(tempDir, resource("signed-nokid-noscope.tar.gz"));
    configureBundle(null);
    config.addKey("default", rsaKey());

    startPlugin();

    verify(mockLogger, atLeastOnce()).info(eq("All bundles initially activated"));
    assertNotNull(store.getBundles().get("test-bundle"));
  }

  /** ...and reject it when tampered, on that same path. */
  @Test
  void activation_failsForTamperedBundleFromGlobalKeysAlone(@TempDir Path tempDir) throws Exception {
    serveBundle(
        tempDir,
        TarballRewriter.replace(
            resource("signed-nokid-noscope.tar.gz"), "/src/policy.rego", "package main\n"));
    configureBundle(null);
    config.addKey("default", rsaKey());

    startPlugin();

    verify(mockLogger, never()).info(eq("All bundles initially activated"));
    assertTrue(store.getBundles().isEmpty());
    assertFailedWith("digest mismatch");
  }

  /**
   * Global keys alone do not make a signature mandatory, as in OPA: an unsigned bundle activates,
   * with OPA's startup warning that a {@code signing} block is needed to require one.
   */
  @Test
  void activation_succeedsForUnsignedBundleFromGlobalKeysAloneWithAWarning(@TempDir Path tempDir)
      throws Exception {
    serveBundle(
        tempDir,
        TarballRewriter.remove(resource("signed-nokid-noscope.tar.gz"), "/.signatures.json"));
    configureBundle(null);
    config.addKey("default", rsaKey());

    startPlugin();

    verify(mockLogger).info(eq("All bundles initially activated"));
    assertFalse(store.getBundles().isEmpty());
    verify(mockLogger)
        .warn(startsWith("Bundle '%s': Keys are configured but no \"signing\" block is set"), eq("test-bundle"));
  }

  /** Without a signing block, an unsigned bundle activates as before — this stays backwards-compatible. */

  @Test
  void activation_succeedsForUnsignedBundleWithoutSigningConfig(@TempDir Path tempDir)
      throws Exception {
    serveBundle(tempDir, resource("unsigned.tar.gz"));
    configureBundle(null);

    startPlugin();

    verify(mockLogger, atLeastOnce()).info(eq("All bundles initially activated"));
    assertNotNull(store.getBundles().get("test-bundle"));
  }

  // -------------------------------------------------------------------------------------------
  // Helpers
  // -------------------------------------------------------------------------------------------

  private Set<String> validate() {
    PluginManager manager = buildManager();
    Set<String> errors = new BundlePlugin().validate(manager);
    assertFalse(errors == null, "validate must not return null");
    return errors;
  }

  private void startPlugin() throws InterruptedException {
    PluginManager manager = buildManager();
    BundlePlugin plugin = (BundlePlugin) new BundlePlugin().initialize(manager);
    plugin.start();
    awaitOutcome(() -> !store.getBundles().isEmpty());
    plugin.stop();
  }

  /** Wait for the first activation to succeed or log an error, rather than for a fixed time. */
  private void awaitOutcome(java.util.function.BooleanSupplier succeeded) throws InterruptedException {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      if (succeeded.getAsBoolean() || !loggedErrors().isEmpty()) {
        return;
      }
      Thread.sleep(20);
    }
    org.junit.jupiter.api.Assertions.fail("activation neither succeeded nor failed within 10s");
  }

  /** Every error the plugin logged, with its arguments, for reason-checking. */
  private List<String> loggedErrors() {
    return org.mockito.Mockito.mockingDetails(mockLogger).getInvocations().stream()
        .filter(invocation -> invocation.getMethod().getName().equals("error"))
        .map(invocation -> java.util.Arrays.toString(invocation.getArguments()))
        .collect(java.util.stream.Collectors.toList());
  }

  private void assertFailedWith(String reason) {
    assertTrue(loggedErrors().stream().anyMatch(e -> e.contains(reason)), "expected '" + reason + "' in " + loggedErrors());
  }

  private PluginManager buildManager() {
    return new PluginManager.Builder()
        .withId("test-opa")
        .withStore(store)
        .withConfig(config)
        .withLogger(mockLogger)
        .build();
  }

  private void configureBundle(SigningConfig signing) {
    Config.BundleConfig bundle =
        new Config.BundleConfig().setService("test-service").setResource("test.tar.gz");
    bundle.setSigning(signing);
    config.setBundles(Collections.singletonMap("test-bundle", bundle));
    if (config.getServices() == null) {
      config.setServices(
          Collections.singletonMap(
              "test-service",
              new Config.ServiceConfig().setName("test-service").setUrl("file:///tmp/bundles")));
    }
  }

  /** Write the bundle into {@code dir} and point the service at it. */
  private void serveBundle(Path dir, byte[] bundle) throws IOException {
    Files.write(dir.resolve("test.tar.gz"), bundle);
    config.setServices(
        Collections.singletonMap(
            "test-service",
            new Config.ServiceConfig().setName("test-service").setUrl(dir.toUri().toString())));
  }

  private static KeyConfig rsaKey() {
    return new KeyConfig()
        .setAlgorithm("RS256")
        .setKey(new String(resource("rsa.pub"), StandardCharsets.UTF_8));
  }

  /** Rewrite the signed policy file so its digest no longer matches the signature. */
  private static byte[] tamper(byte[] tarball) {
    return TarballRewriter.replace(
        tarball, "/src/policy.rego", "package main\n\nallow := true\n");
  }

  private static byte[] resource(String name) {
    try (InputStream in =
        BundlePluginSigningTest.class.getResourceAsStream("/bundle/signing/" + name)) {
      assertNotNull(in, "missing test fixture: " + name);
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
