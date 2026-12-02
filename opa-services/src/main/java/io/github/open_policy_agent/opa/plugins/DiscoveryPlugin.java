package io.github.open_policy_agent.opa.plugins;

import io.github.open_policy_agent.opa.bundle.KeyConfig;
import io.github.open_policy_agent.opa.bundle.SignedTarball;
import io.github.open_policy_agent.opa.bundle.SigningConfig;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.config.EnvInterpolator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plugin that implements OPA's discovery protocol for dynamic configuration updates.
 *
 * <p>The discovery plugin downloads a special bundle containing OPA configuration (not policy). The
 * configuration from the discovery bundle is used to configure other plugins dynamically.
 *
 * <p>Key behaviors:
 *
 * <ul>
 *   <li>Discovery bundles must NOT contain .rego files (will be rejected with error)
 *   <li>Discovery bundles contain a data.json file with configuration, read from the node named by
 *       {@code decision} (else {@code name}, else the data root)
 *   <li>The discovered configuration is merged under the boot configuration (see {@link
 *       DiscoveryMerge}); the boot {@code discovery} block, services and labels always win
 *   <li>If initial discovery load fails, plugin status is ERROR and Opa is not ready
 *   <li>If discovery update fails but existing config exists, logs error and keeps old config
 *   <li>Each successful load calls {@link PluginManager#updateConfig(Config)}. Plugins that read
 *       their config when initialized only see what discovery produced before they started
 * </ul>
 */
public final class DiscoveryPlugin implements Plugin {

  private static final ObjectMapper MAPPER = JsonMapper.shared();
  private static final Set<String> SUPPORTED_KEYS =
      Set.of("name", "decision", "prefix", "service", "resource", "polling", "signing");

  private PluginManager manager;
  private ScheduledExecutorService scheduler;
  private DiscoveryBundle discoveryBundle;

  public DiscoveryPlugin() {}

  @Override
  public Set<String> validate(PluginManager manager) {
    Set<String> errors = new HashSet<>();

    Config.DiscoveryConfig discovery = manager.getConfig().getDiscovery();
    if (discovery == null) {
      return errors; // No discovery configured is valid
    }

    final String service = resolveService(manager.getConfig());
    if (service == null) {
      final Map<String, Config.ServiceConfig> services = manager.getConfig().getServices();
      errors.add(
          "Discovery has missing or empty service reference"
              + (services != null && services.size() > 1 ? ": more than one service is defined" : ""));
    } else if (manager.getConfig().getService(service) == null) {
      errors.add("Discovery references non-existent service '" + service + "'");
    }

    if (resolveResource(discovery) == null) {
      errors.add("Discovery has missing or empty resource path");
    }

    errors.addAll(BundleDownloader.validatePolling(discovery.getPolling(), "Discovery"));

    // Discovery verifies its bundle with the boot keys before the bundle plugin validates them, so
    // check them here, as Go does while parsing the discovery config.
    Map<String, KeyConfig> keys = manager.getConfig().getKeys();
    errors.addAll(BundlePlugin.validateKeys(keys));
    errors.addAll(BundlePlugin.validateSigning(discovery.getSigning(), keys, "Discovery"));

    return errors;
  }

  @Override
  public Plugin initialize(PluginManager manager) {
    DiscoveryPlugin plugin = new DiscoveryPlugin();
    plugin.manager = manager;
    plugin.scheduler = BundleDownloader.newPollScheduler("opa-discovery-scheduler");

    Config.DiscoveryConfig discoveryConfig = manager.getConfig().getDiscovery();
    if (discoveryConfig != null) {
      warnOnUnsupportedKeys(manager);
      String name = discoveryConfig.getName() != null ? discoveryConfig.getName() : "discovery";

      final String service = resolveService(manager.getConfig());
      ServicePlugin.Service svc = null;
      Plugin raw = manager.getPlugin("services");
      if (raw instanceof ServicePlugin) {
        svc = ((ServicePlugin) raw).getService(service);
        // Validate caught the missing-service case earlier; assert defensively when the
        // ServicePlugin IS registered but the lookup fails — never silently fall back to the
        // default HTTP client and skip the configured TLS context.
        if (svc == null) {
          throw new PluginInitializationException(
                  "Discovery plugin: service '" + service + "' not found in ServicePlugin")
              .withContext("serviceName", service);
        }
      }
      // raw==null path: tests that wire DiscoveryPlugin directly without a ServicePlugin.
      // svc stays null and BundleDownloader falls back to a default HTTP client.

      plugin.discoveryBundle =
          new DiscoveryBundle(name, manager, svc, configPath(discoveryConfig))
              .setService(service)
              .setResource(resolveResource(discoveryConfig))
              .setPolling(discoveryConfig.getPolling());
      // The boot keys are snapshotted here, before any discovered config can replace them: they are
      // the trust anchor both for verifying the discovery bundle and for detecting a discovered
      // config that tries to redefine them.
      plugin.discoveryBundle.setSigning(
          discoveryConfig.getSigning(), copyKeys(manager.getConfig().getKeys()));
      if (discoveryConfig.getSigning() == null && BundlePlugin.hasKeys(manager.getConfig().getKeys())) {
        manager.getLogger().warn("Discovery '%s': " + BundlePlugin.keysWithoutSigningWarning("the discovery bundle"), name);
      }
    }

    return plugin;
  }

  /**
   * Selects the config node by OPA's rule and substitutes {@code ${VAR}} in its JSON text, escaping
   * the values so they cannot change the document's structure (undefined variables stay as written).
   */
  static JsonNode selectConfig(JsonNode data, List<String> path, Map<String, String> env) {
    JsonNode node = data;
    for (String segment : path) {
      node = node.path(segment);
    }
    if (node.isMissingNode()) {
      throw new IllegalStateException("undefined configuration");
    }
    return MAPPER.readTree(
        EnvInterpolator.interpolateLenient(
            MAPPER.writeValueAsString(node), name -> jsonEscaped(env.get(name))));
  }

  private static String jsonEscaped(String value) {
    if (value == null) {
      return null;
    }
    final String quoted = MAPPER.writeValueAsString(value);
    return quoted.substring(1, quoted.length() - 1);
  }

  private static void warnOnUnsupportedKeys(PluginManager manager) {
    for (String key : manager.getBootConfigTree().path("discovery").propertyNames()) {
      if (!SUPPORTED_KEYS.contains(key)) {
        manager.getLogger().warn("Discovery: ignoring unsupported configuration key '%s'", key);
      }
    }
  }

  private static String resolveService(Config config) {
    final String configured = config.getDiscovery().getService();
    if (configured != null && !configured.isEmpty()) {
      return configured;
    }
    final Map<String, Config.ServiceConfig> services = config.getServices();
    return services != null && services.size() == 1 ? services.keySet().iterator().next() : null;
  }

  private static String resolveResource(Config.DiscoveryConfig discovery) {
    if (discovery.getResource() != null && !discovery.getResource().isEmpty()) {
      return discovery.getResource();
    }
    final String name = trimSlashes(discovery.getName());
    final String prefix = discovery.getPrefix() != null ? discovery.getPrefix() : "bundles";
    return name.isEmpty() ? null : trimSlashes(prefix) + "/" + name;
  }

  private static List<String> configPath(Config.DiscoveryConfig discovery) {
    final String path =
        discovery.getDecision() != null ? discovery.getDecision() : discovery.getName();
    final String trimmed = trimSlashes(path);
    return trimmed.isEmpty() ? List.of() : List.of(trimmed.split("/"));
  }

  private static String trimSlashes(String path) {
    return path == null ? "" : path.replaceAll("^/+|/+$", "");
  }

  /**
   * The boot keys copied field by field: {@link KeyConfig} is mutable, so a shallow copy would still
   * let a later change to the boot config's key objects move the trust anchor.
   */
  private static Map<String, KeyConfig> copyKeys(Map<String, KeyConfig> keys) {
    if (keys == null) {
      return null;
    }
    Map<String, KeyConfig> copy = new HashMap<>();
    keys.forEach(
        (id, key) ->
            copy.put(
                id,
                key == null
                    ? null
                    : new KeyConfig()
                        .setKey(key.getKey())
                        .setPrivateKey(key.getPrivateKey())
                        .setAlgorithm(key.getAlgorithm())
                        .setScope(key.getScope())));
    return copy;
  }

  @Override
  public void start() {
    if (discoveryBundle == null) {
      manager.updatePluginStatus("discovery", PluginManager.Status.OK);
      return;
    }

    CompletableFuture<Void> initialActivation = discoveryBundle.startPolling(scheduler);

    initialActivation
        .thenRun(
            () -> {
              manager.getLogger().info("Discovery bundle initially activated");
              manager.updatePluginStatus("discovery", PluginManager.Status.OK);
            })
        .exceptionally(
            ex -> {
              manager.getLogger().error("Discovery activation failed: %s", ex.getMessage());
              manager.updatePluginStatus("discovery", PluginManager.Status.ERROR);
              return null;
            });
  }

  @Override
  public void stop() {
    if (scheduler != null) {
      manager.getLogger().info("Stopping discovery plugin...");
      scheduler.shutdown();
      try {
        if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
          manager
              .getLogger()
              .warn("Discovery plugin scheduler did not terminate, forcing shutdown");
          scheduler.shutdownNow();
        }
      } catch (InterruptedException e) {
        manager.getLogger().warn("Interrupted while stopping discovery plugin");
        scheduler.shutdownNow();
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * Internal class representing the discovery bundle.
   *
   * <p>Handles downloading, validation, and activation of discovery configuration.
   */
  private static class DiscoveryBundle extends BundleDownloader {
    private final List<String> configPath;
    private Config discoveredConfig; // Store the last successfully loaded config
    private JsonNode lastMergedTree;

    private SigningConfig signing;

    /** Keys from the boot configuration, captured before discovery can replace them. */
    private Map<String, KeyConfig> bootKeys;

    private DiscoveryBundle(
        String name, PluginManager manager, ServicePlugin.Service service, List<String> configPath) {
      super(name, "discovery", manager, service, false);
      manager.setDiscoveryStatus(status);
      this.configPath = configPath;
    }

    private void setSigning(SigningConfig signing, Map<String, KeyConfig> bootKeys) {
      this.signing = signing;
      this.bootKeys = bootKeys;
    }

    @Override
    public DiscoveryBundle setService(String service) {
      super.setService(service);
      return this;
    }

    @Override
    public DiscoveryBundle setResource(String resource) {
      super.setResource(resource);
      return this;
    }

    @Override
    public DiscoveryBundle setPolling(Config.PollingConfig polling) {
      super.setPolling(polling);
      return this;
    }

    @Override
    protected void activateBundle(byte[] bundleData) {
      try {
        // Verify before parsing: the payload of a discovery bundle is the configuration itself, so
        // acting on an unverified one would let whoever served it rewrite bundle signing settings.
        // Uses the boot keys, never keys from a previously discovered config, so the trust anchor
        // cannot be moved by the thing being verified.
        SignedTarball.verify(bundleData, signing, bootKeys, maxSizeBytes);

        DiscoveryBundleContent content = parseDiscoveryBundle(bundleData);

        // Validate: discovery bundles should not contain Rego
        if (content.hasRegoFiles) {
          manager.updatePluginStatus("discovery", PluginManager.Status.WARN);
          throw new IllegalStateException(
              "Discovery bundle contains .rego files, which is not allowed. "
                  + "Discovery bundles should only contain configuration data.");
        }
        if (content.data == null) {
          throw new IllegalStateException("Discovery bundle does not contain configuration data");
        }
        status.downloaded(bundleData.length);

        final JsonNode selected = selectConfig(content.data, configPath, System.getenv());
        // A discovered config must not redefine a key from the boot config: allowing that would let
        // the discovery service swap the verification key and then serve bundles signed by itself.
        // Matches Go's "updates to keys specified in the boot configuration are not allowed".
        // Checked whenever boot keys exist, not just when discovery.signing is set: Go's discovery
        // config always carries a Signing block (v1/plugins/discovery/config.go injects one from the
        // keys when the config has none), so the guard is unconditional there too. Checked before
        // the boot config is merged over the discovered one, as Go's processBundle does.
        // Go keeps each discovered section raw and parses only the keys here (keys.ParseKeysConfig),
        // so an invalid key fails the activation whether or not it collides with a boot key, and
        // nothing else in the discovered config is read until the merge.
        final Map<String, KeyConfig> discoveredKeys = discoveredKeys(selected);
        for (Map.Entry<String, KeyConfig> key : discoveredKeys.entrySet()) {
          final Set<String> invalid = BundlePlugin.validateKey(key.getValue(), key.getKey());
          if (!invalid.isEmpty()) {
            throw new IllegalStateException(String.join(", ", invalid));
          }
        }
        if (bootKeys != null && !bootKeys.isEmpty()) {
          final String clash = findBootKeyOverride(discoveredKeys);
          if (clash != null) {
            throw new IllegalStateException(
                "Discovered configuration changes key '"
                    + clash
                    + "', but updates to keys specified in the boot configuration are not allowed");
          }
        }
        final DiscoveryMerge.Result merged =
            DiscoveryMerge.merge(manager.getBootConfigTree(), selected, service);
        final String overridden =
            merged.overriddenKeys().isEmpty()
                ? null
                : "Keys in the discovered configuration overridden by boot configuration: "
                    + String.join(", ", merged.overriddenKeys());

        if (lastMergedTree != null && DiscoveryMerge.sameJson(lastMergedTree, merged.tree())) {
          manager.getLogger().debug("Discovery '%s': Configuration unchanged", name);
        } else {
          final Config config = MAPPER.treeToValue(merged.tree(), Config.class);
          keepBootServices(config, merged.unchangedServices());
          manager.updateConfig(config);
          discoveredConfig = config;
          lastMergedTree = merged.tree();
          manager.getLogger().info("Discovery '%s': Configuration loaded successfully", name);
          if (overridden != null) {
            manager.getLogger().debug("Discovery '%s': %s", name, overridden);
          }
        }
        status.activated(content.revision);
        status.setMessage(overridden);

      } catch (Exception e) {
        manager.getLogger().error("Discovery '%s': %s", name, "Failed to activate discovery bundle: " + e.getMessage());
        if (discoveredConfig != null) {
          manager.getLogger().warn("Discovery '%s': Continuing with previous configuration", name);
        }
        // The downloader records the failure and fails the initial activation if there is none yet.
        throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException(e);
      }
    }

    /**
     * Services that discovery leaves as they are come back from the tree as plain config, which
     * loses what a tree cannot hold ({@code SSLContext}, key stores), so those are the boot config's.
     */
    private void keepBootServices(Config config, Set<String> unchangedServices) {
      final Map<String, Config.ServiceConfig> bootServices = manager.getBootConfig().getServices();
      if (bootServices == null || config.getServices() == null) {
        return;
      }
      for (String name : unchangedServices) {
        if (bootServices.containsKey(name) && config.getServices().containsKey(name)) {
          config.getServices().put(name, bootServices.get(name));
        }
      }
    }

    /**
     * Find a key the discovered config redefines with different material, or {@code null} if none.
     *
     * <p>Adding new keys is fine, as is repeating a boot key verbatim; only a <em>changed</em>
     * definition is rejected. Compared field by field rather than via {@code equals}, which {@link
     * KeyConfig} deliberately does not define.
     */
    private String findBootKeyOverride(Map<String, KeyConfig> discovered) {
      for (Map.Entry<String, KeyConfig> entry : discovered.entrySet()) {
        KeyConfig boot = bootKeys.get(entry.getKey());
        if (boot != null && !sameKey(boot, entry.getValue())) {
          return entry.getKey();
        }
      }
      return null;
    }

    /** The {@code keys} of a discovered config, which Go requires to be an object when present. */
    private static Map<String, KeyConfig> discoveredKeys(JsonNode config) {
      final JsonNode keys = config.path("keys");
      if (keys.isMissingNode() || keys.isNull()) {
        return Map.of();
      }
      if (!keys.isObject()) {
        throw new IllegalStateException("invalid keys configuration: expected an object");
      }
      return MAPPER.convertValue(keys, new TypeReference<LinkedHashMap<String, KeyConfig>>() {});
    }

    /** Go compares the key structs, where an unset field and {@code ""} are the same zero value. */
    private static boolean sameKey(KeyConfig a, KeyConfig b) {
      return orEmpty(a.getKey()).equals(orEmpty(b.getKey()))
          && orEmpty(a.getPrivateKey()).equals(orEmpty(b.getPrivateKey()))
          && orEmpty(a.getAlgorithm()).equals(orEmpty(b.getAlgorithm()))
          && orEmpty(a.getScope()).equals(orEmpty(b.getScope()));
    }

    private static String orEmpty(String value) {
      return value == null ? "" : value;
    }

    /**
     * Parse a discovery bundle and extract configuration data.
     *
     * @param bundleData raw tarball bytes
     * @return parsed bundle content with config and validation flags
     */
    private DiscoveryBundleContent parseDiscoveryBundle(byte[] bundleData) throws IOException {
      DiscoveryBundleContent content = new DiscoveryBundleContent();

      try (ByteArrayInputStream byteIn = new ByteArrayInputStream(bundleData);
          GZIPInputStream gzipIn = new GZIPInputStream(byteIn);
          TarArchiveInputStream tarIn = new TarArchiveInputStream(gzipIn, true)) {

        TarArchiveEntry entry;
        while ((entry = tarIn.getNextEntry()) != null) {
          String entryName =
              entry.getName().startsWith("/") ? entry.getName().substring(1) : entry.getName();

          // Only regular files, as OPA reads and SignedTarball verifies.
          if (!entry.isDirectory()
              && (entry.getLinkFlag() == TarConstants.LF_NORMAL || entry.getLinkFlag() == TarConstants.LF_OLDNORM)) {
            if (entryName.endsWith(".rego")) {
              content.hasRegoFiles = true;
              manager
                  .getLogger()
                  .warn(
                      "Discovery '%s': Found .rego file '%s' in discovery bundle", name, entryName);
            } else if (entryName.equals("data.json")) {
              content.data = MAPPER.readTree(tarIn.readAllBytes());
            } else if (entryName.equals(".manifest")) {
              content.revision = MAPPER.readTree(tarIn.readAllBytes()).path("revision").asString("");
            }
          }
        }
      }

      return content;
    }
  }

  /** Container for discovery bundle parsing results. */
  private static class DiscoveryBundleContent {
    JsonNode data;
    String revision = "";
    boolean hasRegoFiles = false;
  }
}
