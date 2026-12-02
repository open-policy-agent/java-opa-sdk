package io.github.open_policy_agent.opa.plugins;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import io.github.open_policy_agent.opa.bundle.KeyConfig;
import io.github.open_policy_agent.opa.bundle.SigningConfig;
import io.github.open_policy_agent.opa.bundle.TarballBundleLoader;
import io.github.open_policy_agent.opa.config.Config;

public final class BundlePlugin implements Plugin {

  private final Map<String, Bundle> bundles = new HashMap<>();
  private PluginManager manager;
  private ScheduledExecutorService scheduler;

  public BundlePlugin() {}

  public Set<String> validate(PluginManager manager) {
    Set<String> errors = new HashSet<>();

    // Keys are validated whether or not any bundle references them, matching Go, which validates the
    // whole keys block while parsing the config.
    errors.addAll(validateKeys(manager.getConfig().getKeys()));

    if (manager.getConfig().getBundles() == null || manager.getConfig().getBundles().isEmpty()) {
      return errors; // No bundles configured is valid
    }

    for (Map.Entry<String, Config.BundleConfig> entry :
        manager.getConfig().getBundles().entrySet()) {
      String name = entry.getKey();
      Config.BundleConfig bundle = entry.getValue();

      if (name == null || name.isEmpty()) {
        errors.add("Bundle with missing or empty name");
      } else {
        if (bundle.getService() == null || bundle.getService().isEmpty()) {
          errors.add("Bundle '" + name + "' has missing or empty service reference");
        } else if (manager.getConfig().getService(bundle.getService()) == null) {
          // Fail fast on typos in the service name. Without this, a misconfigured bundle would
          // pass validate() and only surface on the first download attempt (as a log line).
          errors.add(
              "Bundle '" + name + "' references unknown service '" + bundle.getService() + "'");
        }
        if (bundle.getResource() == null || bundle.getResource().isEmpty()) {
          errors.add("Bundle '" + name + "' has missing or empty resource path");
        }
        errors.addAll(BundleDownloader.validatePolling(bundle.getPolling(), "Bundle '" + name + "'"));
        String trigger = bundle.getTrigger();
        if (!Config.TRIGGER_PERIODIC.equals(trigger) && !Config.TRIGGER_MANUAL.equals(trigger)) {
          errors.add("Bundle '" + name + "' has invalid trigger '" + trigger + "', expected 'periodic' or 'manual'");
        } else if (Config.TRIGGER_MANUAL.equals(trigger) && bundle.getPolling() != null) {
          errors.add("Bundle '" + name + "' must not set polling with trigger 'manual'");
        }
        errors.addAll(validateSigning(bundle.getSigning(), manager.getConfig().getKeys(), "Bundle '" + name + "'"));
      }
    }
    return errors;
  }

  /**
   * Algorithms a verification key may declare, mirroring Go's {@code keys.IsSupportedAlgorithm}.
   * {@code EdDSA} is deliberately absent: OPA does not support it for bundle signing, even though the
   * {@code io.jwt} builtins verify it.
   */
  private static final Set<String> SUPPORTED_KEY_ALGORITHMS =
      Set.of(
          "ES256", "ES384", "ES512",
          "HS256", "HS384", "HS512",
          "PS256", "PS384", "PS512",
          "RS256", "RS384", "RS512");

  /**
   * Check one key the way Go's {@code keys.Config.validateAndInjectDefaults} does: key material must
   * be present, and the algorithm must be supported. Go rejects these while parsing the config, so
   * catching them here keeps a bad key from surviving until the first download. An entry with no
   * body ({@code keys: {k1: }}) is Go's zero value, which has no key material.
   */
  static Set<String> validateKey(KeyConfig key, String id) {
    Set<String> errors = new HashSet<>();
    if (key == null) {
      errors.add("Invalid keys configuration: no keys provided for key ID '" + id + "'");
      return errors;
    }
    boolean noKey = key.getKey() == null || key.getKey().isEmpty();
    boolean noPrivateKey = key.getPrivateKey() == null || key.getPrivateKey().isEmpty();
    if (noKey && noPrivateKey) {
      errors.add("Invalid keys configuration: no keys provided for key ID '" + id + "'");
    }
    if (!SUPPORTED_KEY_ALGORITHMS.contains(key.getAlgorithm())) {
      errors.add(
          "Key '" + id + "' has unsupported algorithm '" + key.getAlgorithm()
              + "' (expected one of RS/PS/ES/HS 256, 384, or 512)");
    }
    return errors;
  }

  /**
   * Check a bundle's {@code signing} block against the top-level {@code keys}, matching Go-OPA's
   * {@code VerificationConfig.ValidateAndInjectDefaults}. Catching this here means a typo'd key name
   * fails startup rather than the first download.
   */
  static Set<String> validateSigning(
      SigningConfig signing, Map<String, KeyConfig> keys, String subject) {
    Set<String> errors = new HashSet<>();
    if (signing == null) {
      return errors;
    }
    String keyid = signing.getKeyid();
    if (keyid != null && !keyid.isEmpty() && (keys == null || !keys.containsKey(keyid))) {
      errors.add(subject + " signing.keyid '" + keyid + "' not found in the keys config");
    } else if ((keyid == null || keyid.isEmpty()) && (keys == null || keys.isEmpty())) {
      // With no keyid and no keys there is nothing the JWS 'kid' header could resolve to either.
      errors.add(
          subject + " has a signing config but no verification keys are configured (top-level 'keys')");
    }
    return errors;
  }

  /** Every key in a {@code keys} block, checked with {@link #validateKey}. */
  static Set<String> validateKeys(Map<String, KeyConfig> keys) {
    Set<String> errors = new HashSet<>();
    if (keys != null) {
      keys.forEach((id, key) -> errors.addAll(validateKey(key, id)));
    }
    return errors;
  }

  /**
   * OPA's startup warning for top-level keys without a {@code signing} block, which verify a
   * signature when the bundle carries one but do not require one.
   */
  static String keysWithoutSigningWarning(String which) {
    return "Keys are configured but no \"signing\" block is set for " + which + ": a signature is verified"
        + " when present, but a bundle without a .signatures.json file is accepted. Add a \"signing\" block"
        + " to require signatures.";
  }

  static boolean hasKeys(Map<String, KeyConfig> keys) {
    return keys != null && !keys.isEmpty();
  }

  public Plugin initialize(PluginManager manager) {
    BundlePlugin plugin = new BundlePlugin();
    plugin.manager = manager;
    plugin.scheduler = BundleDownloader.newPollScheduler("opa-bundle-scheduler");

    // ServicePlugin is initialized before BundlePlugin by Opa.Builder, so it's safe to look up
    // here. When absent (e.g. a test constructing BundlePlugin directly), fall back to a default
    // HttpClient; that path still supports file:// URIs and unauthenticated HTTP.
    ServicePlugin servicePlugin = null;
    Plugin raw = manager.getPlugin("services");
    if (raw instanceof ServicePlugin) {
      servicePlugin = (ServicePlugin) raw;
    }

    if (manager.getConfig().getBundles() != null) {
      for (Map.Entry<String, Config.BundleConfig> entry :
          manager.getConfig().getBundles().entrySet()) {
        String name = entry.getKey();
        Config.BundleConfig bundleConfig = entry.getValue();

        ServicePlugin.Service svc =
            servicePlugin == null ? null : servicePlugin.getService(bundleConfig.getService());

        Bundle bundle =
            new Bundle(name, manager, svc)
                .setService(bundleConfig.getService())
                .setResource(bundleConfig.getResource())
                .setPolling(bundleConfig.getPolling());
        bundle.setManualTrigger(Config.TRIGGER_MANUAL.equals(bundleConfig.getTrigger()));
        bundle.setMaxSizeBytes(bundleConfig.getMaxSizeBytes());
        bundle.setSigning(bundleConfig.getSigning(), manager.getConfig().getKeys());
        if (bundleConfig.getSigning() == null && hasKeys(manager.getConfig().getKeys())) {
          // OPA's warning for keys that verify a signature when present but do not require one.
          manager.getLogger().warn("Bundle '%s': " + keysWithoutSigningWarning("this bundle"), name);
        }
        plugin.bundles.put(name, bundle);
      }
    }

    return plugin;
  }

  public void start() {
    if (bundles.isEmpty()) {
      manager.updatePluginStatus("bundles", PluginManager.Status.OK);
      return;
    }

    // Set initial status so wait logic knows plugin is registered
    manager.updatePluginStatus("bundles", PluginManager.Status.NOT_READY);

    // Collect all initial activation futures
    CompletableFuture<?>[] activationFutures =
        bundles.values().stream()
            .map(bundle -> bundle.startPolling(scheduler))
            .toArray(CompletableFuture[]::new);

    // Wait for all bundles to complete initial activation
    CompletableFuture.allOf(activationFutures)
        .thenRun(
            () -> {
              manager.getLogger().info("All bundles initially activated");
              manager.updatePluginStatus("bundles", PluginManager.Status.OK);
            })
        .exceptionally(
            ex -> {
              manager.getLogger().error("Bundle activation failed: %s", ex.getMessage());
              manager.updatePluginStatus("bundles", PluginManager.Status.ERROR);
              return null;
            });
  }

  /** Get a bundle by name (primarily for tests and status reporting). */
  public Bundle getBundle(String name) {
    return bundles.get(name);
  }

  @Override
  public void stop() {
    if (scheduler != null) {
      manager.getLogger().info("Stopping bundles plugin...");
      scheduler.shutdown();
      try {
        if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
          manager.getLogger().warn("Bundles plugin scheduler did not terminate, forcing shutdown");
          scheduler.shutdownNow();
        }
      } catch (InterruptedException e) {
        manager.getLogger().warn("Interrupted while stopping bundles plugin");
        scheduler.shutdownNow();
        Thread.currentThread().interrupt();
      }
    }
  }

  /** Bundle downloader that activates policy and data bundles. */
  public static class Bundle extends BundleDownloader {

    private SigningConfig signing;
    private Map<String, KeyConfig> keys;

    private Bundle(String name, PluginManager manager, ServicePlugin.Service authService) {
      super(name, manager, authService);
      manager.registerBundleStatus(status);
    }

    /**
     * Require this bundle's signature to verify on every activation. A {@code null} {@code signing}
     * disables verification, matching a config with no {@code signing} block.
     */
    void setSigning(SigningConfig signing, Map<String, KeyConfig> keys) {
      this.signing = signing;
      this.keys = keys;
    }

    public String getName() {
      return name;
    }

    @Override
    public Bundle setService(String service) {
      super.setService(service);
      return this;
    }

    public String getService() {
      return service;
    }

    @Override
    public Bundle setResource(String resource) {
      super.setResource(resource);
      return this;
    }

    public String getResource() {
      return resource;
    }

    @Override
    public Bundle setPolling(Config.PollingConfig polling) {
      super.setPolling(polling);
      return this;
    }

    public Config.PollingConfig getPolling() {
      return polling;
    }

    @Override
    protected void activateBundle(byte[] bundleData) {
      try {
        // Load bundle using TarballBundleLoader
        TarballBundleLoader loader =
            new TarballBundleLoader(name, bundleData, maxSizeBytes)
                .withSignatureVerification(signing, keys);
        loader.load(manager.getStore());
        status.loadFinished();
        status.downloaded(bundleData.length);

        manager.getLogger().info("Bundle '%s': Activated", name);
        manager.notifyBundleActivation(name);
        status.activated(BundleStatus.revisionOf(manager.getStore().getBundles().get(name)));

      } catch (Exception e) {
        manager.getLogger().error("Bundle '%s': Activation failed: %s", name, e.getMessage());
        // Re-throw to fail initial activation; the message is what the status reports.
        throw new RuntimeException(e.getMessage() != null ? e.getMessage() : e.toString(), e);
      }
    }
  }
}
