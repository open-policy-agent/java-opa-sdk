package io.github.open_policy_agent.opa.plugins;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/**
 * Signature verification for discovery bundles.
 *
 * <p>Discovery carries more weight than an ordinary bundle: its payload <em>is</em> the OPA
 * configuration, so an unverified discovery bundle can rewrite {@code bundles[_].signing} and {@code
 * keys} and thereby defeat bundle signing entirely. These tests cover both the verification itself
 * and the rule that a discovered config may not redefine a boot-config key.
 *
 * <p>Fixtures were generated with {@code opa sign}.
 */
class DiscoveryPluginSigningTest {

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
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    assertTrue(new DiscoveryPlugin().validate(buildManager()).isEmpty());
  }

  @Test
  void validate_signingWithUnknownKeyid_returnsError() {
    configureDiscovery(new SigningConfig().setKeyid("nope"));
    config.addKey("default", rsaKey());

    assertTrue(
        new DiscoveryPlugin().validate(buildManager()).stream()
            .anyMatch(e -> e.contains("signing.keyid 'nope' not found")));
  }

  /** Discovery verifies with the boot keys before the bundle plugin validates them, so it checks them. */
  @Test
  void validate_bootKeyWithUnsupportedAlgorithm_returnsError() {
    configureDiscovery(new SigningConfig().setKeyid("k"));
    config.addKey("k", new KeyConfig().setKey("secret").setAlgorithm("HS1"));

    assertTrue(
        new DiscoveryPlugin().validate(buildManager()).stream()
            .anyMatch(e -> e.contains("unsupported algorithm 'HS1'")));
  }

  @Test
  void initialize_doesNotReportTheSigningBlockAsUnsupported() {
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    new DiscoveryPlugin().initialize(buildManager());

    verify(mockLogger, never()).warn(anyString(), eq("signing"));
  }

  @Test
  void validate_signingWithNoKeys_returnsError() {
    configureDiscovery(new SigningConfig());

    assertTrue(
        new DiscoveryPlugin().validate(buildManager()).stream()
            .anyMatch(e -> e.contains("no verification keys are configured")));
  }

  // -------------------------------------------------------------------------------------------
  // Activation
  // -------------------------------------------------------------------------------------------

  @Test
  void activation_appliesConfigFromCorrectlySignedDiscoveryBundle(@TempDir Path dir)
      throws Exception {
    serve(dir, resource("signed-discovery.tar.gz"));
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    Config discovered = runDiscovery();

    assertNotNull(discovered, "expected the discovered config to be applied");
    assertNotNull(discovered.getBundles().get("authz"));
  }

  @Test
  void activation_failsForTamperedDiscoveryBundle(@TempDir Path dir) throws Exception {
    serve(
        dir,
        TarballRewriter.replace(
            resource("signed-discovery.tar.gz"),
            "data.json",
            "{\"default_decision\":\"attacker/allow\"}"));
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    assertNull(runDiscovery(), "a tampered discovery bundle must not be applied");
    assertFailedWith("digest mismatch");
  }

  /** A signing block on discovery makes a signature mandatory. */
  @Test
  void activation_failsForUnsignedDiscoveryBundleWhenSigningConfigured(@TempDir Path dir)
      throws Exception {
    serve(dir, resource("unsigned-discovery.tar.gz"));
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    assertNull(runDiscovery());
    assertFailedWith("must be signed");
  }

  /** A signed discovery bundle with no key configured is rejected, not applied unchecked. */
  @Test
  void activation_failsForSignedDiscoveryBundleWithNoKeys(@TempDir Path dir) throws Exception {
    serve(dir, resource("signed-discovery.tar.gz"));
    configureDiscovery(null);

    assertNull(runDiscovery());
    assertFailedWith("no verification key is configured");
  }

  @Test
  void activation_appliesUnsignedDiscoveryBundleWhenNoSigningConfigured(@TempDir Path dir)
      throws Exception {
    serve(dir, resource("unsigned-discovery.tar.gz"));
    configureDiscovery(null);

    assertNotNull(runDiscovery());
  }

  /**
   * The escalation this feature exists to stop: a validly-signed discovery bundle whose config
   * redefines the boot key, so that subsequent policy bundles would be verified against a key the
   * discovery service controls. Rejected even though the discovery bundle's own signature is good.
   */
  @Test
  void activation_rejectsDiscoveredConfigThatChangesABootKey(@TempDir Path dir) throws Exception {
    serve(dir, resource("signed-discovery-key-override.tar.gz"));
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    assertNull(runDiscovery(), "a discovered config must not be able to replace a boot key");
    assertFailedWith("updates to keys specified in the boot configuration are not allowed");
  }

  /**
   * Repeating a boot key verbatim is not a change, so it is allowed — otherwise a control plane
   * could not echo back the keys it was given, which is a normal thing to do. Fixture's data.json
   * embeds the same {@code rsa.pub} the boot config uses.
   */
  @Test
  void activation_allowsDiscoveredConfigRepeatingTheBootKeyVerbatim(@TempDir Path dir)
      throws Exception {
    serve(dir, resource("signed-discovery-same-key.tar.gz"));
    configureDiscovery(new SigningConfig().setKeyid("default"));
    config.addKey("default", rsaKey());

    Config discovered = runDiscovery();

    assertNotNull(discovered, "an unchanged key must not be treated as an override");
    assertNotNull(discovered.getKeys().get("default"));
  }

  /**
   * The boot-key guard needs only boot keys, not {@code discovery.signing}. The bundle's {@code keyid}
   * claim selects the HMAC key it is verified with.
   */
  @Test
  void activation_rejectsBootKeyOverrideWithNoDiscoverySigningBlock(@TempDir Path dir)
      throws Exception {
    serve(dir, resource("signed-discovery-kid-key-override.tar.gz"));
    configureDiscovery(null);
    config.addKey("hmac", hmacKey());
    config.addKey("default", rsaKey());

    assertNull(runDiscovery(), "a discovered config must not replace a boot key");
    assertTrue(
        loggedErrors().stream().anyMatch(m -> m.contains("boot configuration are not allowed")),
        "expected the boot-key guard to reject it, not verification: " + loggedErrors());
  }

  /**
   * With global keys but no {@code discovery.signing} block a signature is optional, as in OPA, so
   * an unsigned discovery bundle applies, with OPA's startup warning.
   */
  @Test
  void activation_appliesUnsignedDiscoveryBundleFromGlobalKeysAloneWithAWarning(@TempDir Path dir)
      throws Exception {
    serve(dir, TarballRewriter.remove(resource("signed-discovery.tar.gz"), ".signatures.json"));
    configureDiscovery(null);
    config.addKey("default", rsaKey());

    assertNotNull(runDiscovery());
    verify(mockLogger)
        .warn(startsWith("Discovery '%s': Keys are configured but no \"signing\" block is set"), any());
  }

  /**
   * Stripping the signature does not get a discovered config past the boot-key guard either: with
   * global keys it still may not redefine one of them, signed or not.
   */
  @Test
  void activation_rejectsUnsignedDiscoveredConfigThatChangesABootKey(@TempDir Path dir) throws Exception {
    serve(
        dir,
        TarballRewriter.remove(
            resource("signed-discovery-kid-key-override.tar.gz"), ".signatures.json"));
    configureDiscovery(null);
    config.addKey("hmac", hmacKey());
    config.addKey("default", rsaKey());

    assertNull(runDiscovery(), "an unsigned discovery bundle must not change a boot key");
    assertTrue(
        loggedErrors().stream().anyMatch(m -> m.contains("updates to keys specified in the boot configuration")),
        "expected the boot-key guard to reject it: " + loggedErrors());
  }

  /**
   * A key that one discovered config adds does not verify the next discovery bundle: the trust anchor
   * stays the boot keys. The second bundle is signed with the added key, and its {@code keyid} claim
   * names it.
   */
  @Test
  void activation_doesNotVerifyWithAKeyAnEarlierDiscoveredConfigAdded(@TempDir Path dir) throws Exception {
    serve(dir, discoveryBundle("{\"keys\": {\"hmac\": {\"key\": \"mysecret\", \"algorithm\": \"HS256\"}}}"));
    configureDiscovery(null);
    config.getDiscovery().setPolling(new Config.PollingConfig().setMinDelaySeconds(1).setMaxDelaySeconds(1));
    config.addKey("default", rsaKey());

    PluginManager manager = buildManager();
    DiscoveryPlugin plugin = (DiscoveryPlugin) new DiscoveryPlugin().initialize(manager);
    plugin.start();
    try {
      awaitOutcome(() -> manager.getConfig().getKeys().containsKey("hmac"));
      assertTrue(manager.getConfig().getKeys().containsKey("hmac"), () -> "the first config must add the key: " + loggedErrors());

      // Renamed into place, so a poll never reads a partly written file.
      Path next = dir.resolve("next.tar.gz");
      Files.write(next, resource("signed-discovery-kid-key-override.tar.gz"));
      Files.move(next, dir.resolve("discovery.tar.gz"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      awaitOutcome(() -> false);
    } finally {
      plugin.stop();
    }
    assertFailedWith("verification key corresponding to ID hmac not found");
  }

  /**
   * The boot keys are copied when the plugin is initialized, so changing the boot config's key
   * objects afterwards does not change what the discovery bundle is verified with.
   */
  @Test
  void activation_verifiesWithTheBootKeysAsInitialized(@TempDir Path dir) throws Exception {
    serve(dir, resource("signed-discovery-kid-key-override.tar.gz"));
    configureDiscovery(null);
    config.addKey("hmac", new KeyConfig().setAlgorithm("HS256").setKey("not-the-secret"));
    config.addKey("default", rsaKey());

    assertNull(runDiscovery(() -> config.getKeys().get("hmac").setKey("mysecret")));
    assertFailedWith("the signature is not valid for the configured key");
  }

  /**
   * A discovered key that repeats a boot key is not a change, even when it spells an unset field as
   * {@code ""}: Go compares the key structs, where both are the zero value.
   */
  @Test
  void activation_treatsAnEmptyKeyFieldAsUnset(@TempDir Path dir) throws Exception {
    serve(dir, discoveryBundle("{\"keys\": {\"default\": {\"key\": " + jsonString(resourceAsString("rsa.pub"))
        + ", \"algorithm\": \"RS256\", \"scope\": \"\", \"private_key\": \"\"}}}"));
    configureDiscovery(null);
    config.addKey("default", rsaKey());

    assertNotNull(runDiscovery(), () -> "an unchanged key must not be treated as an override: " + loggedErrors());
  }

  /**
   * Go keeps each section of a discovered config raw and parses only its keys before the merge, so
   * a section the merge discards cannot fail discovery, and a config that is not an object fails
   * the way the merge reports it.
   */
  @Test
  void activation_readsOnlyTheKeysOfTheDiscoveredConfig(@TempDir Path dir) throws Exception {
    config.addKey("default", rsaKey());
    configureDiscovery(null);

    serve(dir, discoveryBundle("{\"discovery\": \"x\", \"default_decision\": \"authz/allow\"}"));
    assertNotNull(runDiscovery(), () -> "an unread section must not fail discovery: " + loggedErrors());

    serve(dir, discoveryBundle("null"));
    assertNull(runDiscovery());
    assertTrue(
        loggedErrors().stream().anyMatch(m -> m.contains("Configuration must be an object")),
        "expected the merge's error: " + loggedErrors());
  }

  @Test
  void activation_rejectsDiscoveredKeysThatAreNotAnObject(@TempDir Path dir) throws Exception {
    serve(dir, discoveryBundle("{\"keys\": \"x\"}"));
    configureDiscovery(null);

    assertNull(runDiscovery());
    assertTrue(
        loggedErrors().stream().anyMatch(m -> m.contains("invalid keys configuration")),
        "expected the keys to be rejected: " + loggedErrors());
  }

  /** Go parses the discovered keys before using them, so one without key material fails discovery. */
  @Test
  void activation_rejectsADiscoveredKeyWithoutMaterial(@TempDir Path dir) throws Exception {
    serve(dir, discoveryBundle("{\"keys\": {\"other\": null}}"));
    configureDiscovery(null);

    assertNull(runDiscovery());
    assertTrue(
        loggedErrors().stream().anyMatch(m -> m.contains("no keys provided for key ID 'other'")),
        "expected the key to be rejected: " + loggedErrors());
  }

  // -------------------------------------------------------------------------------------------
  // Helpers
  // -------------------------------------------------------------------------------------------

  /** The unsigned discovery fixture with {@code data.json} replaced. */
  private static byte[] discoveryBundle(String dataJson) {
    return TarballRewriter.replace(resource("unsigned-discovery.tar.gz"), "data.json", dataJson);
  }

  private static String jsonString(String value) {
    return tools.jackson.databind.json.JsonMapper.shared().writeValueAsString(value);
  }

  /** Run discovery to completion and return the config it applied, or {@code null} if it failed. */
  private Config runDiscovery() throws InterruptedException {
    return runDiscovery(() -> {});
  }

  /** {@link #runDiscovery()}, running {@code afterInitialize} between initializing and starting. */
  private Config runDiscovery(Runnable afterInitialize) throws InterruptedException {
    PluginManager manager = buildManager();
    // Written on the download thread, read here.
    java.util.concurrent.atomic.AtomicReference<Config> applied = new java.util.concurrent.atomic.AtomicReference<>();
    manager.registerConfigUpdateListener((oldConfig, newConfig) -> applied.set(newConfig));

    DiscoveryPlugin plugin = (DiscoveryPlugin) new DiscoveryPlugin().initialize(manager);
    afterInitialize.run();
    plugin.start();
    awaitOutcome(() -> applied.get() != null);
    plugin.stop();
    return applied.get();
  }

  /** Wait for the first activation to succeed or log an error, rather than for a fixed time. */
  private void awaitOutcome(java.util.function.BooleanSupplier succeeded) throws InterruptedException {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      if (succeeded.getAsBoolean() || anyErrors()) {
        return;
      }
      Thread.sleep(20);
    }
    org.junit.jupiter.api.Assertions.fail("discovery neither applied a config nor failed within 10s");
  }

  /** Whether the plugin has logged any error yet. */
  private boolean anyErrors() {
    return org.mockito.Mockito.mockingDetails(mockLogger).getInvocations().stream()
        .anyMatch(invocation -> invocation.getMethod().getName().equals("error"));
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

  /** Every message the plugin logged via {@code error(format, name, message)}, for reason-checking. */
  private List<String> loggedErrors() {
    ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
    verify(mockLogger, atLeastOnce()).error(anyString(), any(), args.capture());
    return args.getAllValues().stream().map(String::valueOf).collect(Collectors.toList());
  }

  private void configureDiscovery(SigningConfig signing) {
    Config.DiscoveryConfig discovery =
        // No name or decision: the fixtures hold the configuration at the data root.
        new Config.DiscoveryConfig()
            .setService("test-service")
            .setResource("discovery.tar.gz")
            .setSigning(signing);
    config.setDiscovery(discovery);
    if (config.getServices() == null) {
      config.addService(
          new Config.ServiceConfig().setName("test-service").setUrl("file:///tmp/bundles"));
    }
  }

  private void serve(Path dir, byte[] bundle) throws IOException {
    Files.write(dir.resolve("discovery.tar.gz"), bundle);
    config.setServices(null);
    config.addService(
        new Config.ServiceConfig().setName("test-service").setUrl(dir.toUri().toString()));
  }

  private static KeyConfig rsaKey() {
    return new KeyConfig().setAlgorithm("RS256").setKey(resourceAsString("rsa.pub"));
  }

  /** Matches the secret {@code signed-discovery-kid-key-override.tar.gz} was signed with. */
  private static KeyConfig hmacKey() {
    return new KeyConfig().setAlgorithm("HS256").setKey("mysecret");
  }

  private static byte[] resource(String name) {
    try (InputStream in =
        DiscoveryPluginSigningTest.class.getResourceAsStream("/bundle/signing/" + name)) {
      assertNotNull(in, "missing test fixture: " + name);
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String resourceAsString(String name) {
    return new String(resource(name), StandardCharsets.UTF_8);
  }
}
