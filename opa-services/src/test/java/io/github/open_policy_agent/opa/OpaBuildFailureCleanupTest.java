package io.github.open_policy_agent.opa;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.ir.PolicyNotFoundException;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.plugins.BundlePlugin;
import io.github.open_policy_agent.opa.plugins.DecisionLogPlugin;
import io.github.open_policy_agent.opa.plugins.DiscoveryPlugin;
import io.github.open_policy_agent.opa.plugins.DiscoveryTestSupport;
import io.github.open_policy_agent.opa.plugins.DiscoveryTestSupport.RecordingLogger;
import io.github.open_policy_agent.opa.plugins.Plugin;
import io.github.open_policy_agent.opa.plugins.PluginInitializationException;
import io.github.open_policy_agent.opa.plugins.PluginManager;
import io.github.open_policy_agent.opa.plugins.ServicePlugin;
import io.github.open_policy_agent.opa.plugins.StatusPlugin;
import io.github.open_policy_agent.opa.storage.InMem;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** A build that fails must not leave the threads of the plugins it already started running. */
class OpaBuildFailureCleanupTest {

  private static final int FAILED_BUILDS = 5;

  private static List<String> sdkThreads() {
    final List<String> names = new ArrayList<>();
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      final String name = thread.getName();
      if (thread.isAlive() && name.startsWith("opa-") && (name.endsWith("-scheduler") || name.equals("opa-service-cert-reload"))) {
        names.add(name);
      }
    }
    return names;
  }

  /** The SDK threads alive now that were not alive in the baseline, after giving stopped plugins time to end theirs. */
  private static List<String> leakedThreads(List<String> baseline) throws InterruptedException {
    List<String> leaked = newThreads(baseline);
    final long deadline = System.nanoTime() + 10_000_000_000L;
    while (!leaked.isEmpty() && System.nanoTime() < deadline) {
      Thread.sleep(50);
      leaked = newThreads(baseline);
    }
    return leaked;
  }

  private static List<String> newThreads(List<String> baseline) {
    final List<String> now = sdkThreads();
    for (String name : baseline) {
      now.remove(name);
    }
    Collections.sort(now);
    return now;
  }

  /** Fails the build several times, checks every failure is the expected type and that no thread outlives them, and returns the last failure. */
  private static <T extends Throwable> T assertFailedBuildsLeaveNoThreads(Class<T> type, Supplier<Opa.Builder> builder) throws InterruptedException {
    final List<String> baseline = sdkThreads();
    T last = null;
    for (int i = 0; i < FAILED_BUILDS; i++) {
      last = assertThrows(type, () -> builder.get().build());
    }
    assertEquals(List.of(), leakedThreads(baseline));
    return last;
  }

  /** A config whose bundle is served from the directory, so a build with nothing wrong in it succeeds. */
  private static Config workingConfig(Path dir) throws Exception {
    Files.write(dir.resolve("authz.tar.gz"), DiscoveryTestSupport.bundle("authz", "rev-1"));
    final Config config = new Config();
    config.setServices(Collections.singletonMap("svc", new Config.ServiceConfig().setName("svc").setUrl(dir.toUri().toString())));
    config.setBundles(Collections.singletonMap("authz", new Config.BundleConfig().setService("svc").setResource("authz.tar.gz")));
    return config;
  }

  private static Opa.Builder discoveryBuilder(Path tempDir) {
    final String yaml =
        "services:\n"
            + "  control-plane:\n"
            + "    url: " + tempDir.toUri() + "\n"
            + "discovery:\n"
            + "  service: control-plane\n"
            + "  resource: discovery.tar.gz\n";
    return new Opa.Builder().withConfig(new StringReader(yaml));
  }

  @Test
  void aUserPluginThatFailsToStartLeavesNoThreads() throws Exception {
    final IllegalStateException failure = new IllegalStateException("start failed");

    final IllegalStateException thrown =
        assertFailedBuildsLeaveNoThreads(
            IllegalStateException.class,
            () -> new Opa.Builder().withConfig(new Config()).withWaitForPlugins(false).withPlugin("failing", TestPlugin.failingToStart(failure)));

    assertSame(failure, thrown);
  }

  @Test
  void aUserPluginThatThrowsACheckedExceptionFromStartLeavesNoThreads() throws Exception {
    final IOException failure = new IOException("start failed");

    final IOException thrown =
        assertFailedBuildsLeaveNoThreads(
            IOException.class,
            () -> new Opa.Builder().withConfig(new Config()).withWaitForPlugins(false).withPlugin("failing", TestPlugin.failingToStartSneakily(failure)));

    assertSame(failure, thrown);
  }

  @Test
  void aFailureWhileConstructingOpaLeavesNoThreads() throws Exception {
    assertFailedBuildsLeaveNoThreads(PolicyNotFoundException.class, () -> new Opa.Builder().withConfig(new Config()).withWaitForPlugins(false));
  }

  @Test
  void aUserPluginThatFailsToInitializeStopsThePluginsInitializedBeforeIt() {
    final IllegalStateException failure = new IllegalStateException("initialize failed");
    final RecordingLogger logger = new RecordingLogger();

    final IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () -> new Opa.Builder().withConfig(new Config()).withLogger(logger).withWaitForPlugins(false).withPlugin("failing", TestPlugin.failingToInitialize(failure)).build());

    assertSame(failure, thrown);
    assertTrue(logger.contains("Stopping status plugin"));
  }

  @Test
  void aPluginThatReportsAnErrorWhileWaitingLeavesNoThreads(@TempDir Path tempDir) throws Exception {
    final Config config = workingConfig(tempDir);

    assertFailedBuildsLeaveNoThreads(
        PluginInitializationException.class,
        () -> new Opa.Builder().withConfig(config).withDefaultEntrypoint("authz/main").withWaitForPlugins(true).withPlugin("erroring", TestPlugin.reportingError()));
  }

  @Test
  void aDiscoveryConfigThatFailsValidationLeavesNoThreads(@TempDir Path tempDir) throws Exception {
    final Config discovered = new Config();
    discovered.setBundles(
        Collections.singletonMap("authz", new Config.BundleConfig().setService("missing-service").setResource("authz.tar.gz")));
    Files.write(tempDir.resolve("discovery.tar.gz"), DiscoveryTestSupport.configBundle(discovered));

    assertFailedBuildsLeaveNoThreads(PluginInitializationException.class, () -> discoveryBuilder(tempDir));
  }

  @Test
  void aDiscoveryBundleThatFailsToActivateLeavesNoThreads(@TempDir Path tempDir) throws Exception {
    Files.write(tempDir.resolve("discovery.tar.gz"), DiscoveryTestSupport.configBundleWithRego(new Config()));

    assertFailedBuildsLeaveNoThreads(PluginInitializationException.class, () -> discoveryBuilder(tempDir));
  }

  @Test
  void aSuccessfulBuildStopsNothing(@TempDir Path tempDir) throws Exception {
    final TestPlugin plugin = TestPlugin.healthy();

    final Opa opa =
        new Opa.Builder().withConfig(workingConfig(tempDir)).withDefaultEntrypoint("authz/main").withWaitForPlugins(false).withPlugin("healthy", plugin).build();
    try {
      assertEquals(0, plugin.stops());
    } finally {
      opa.close();
    }

    assertEquals(1, plugin.stops());
  }

  static Stream<Arguments> builtInPlugins() {
    return Stream.of(
        Arguments.of("services", (Supplier<Plugin>) ServicePlugin::new),
        Arguments.of("bundles", (Supplier<Plugin>) BundlePlugin::new),
        Arguments.of("decision_logs", (Supplier<Plugin>) DecisionLogPlugin::new),
        Arguments.of("status", (Supplier<Plugin>) StatusPlugin::new),
        Arguments.of("discovery", (Supplier<Plugin>) DiscoveryPlugin::new));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("builtInPlugins")
  void aBuiltInPluginThatWasInitializedButNeverStartedStopsCleanly(String name, Supplier<Plugin> plugin) {
    final Config config = new Config();
    config.setServices(Collections.singletonMap("control-plane", new Config.ServiceConfig().setName("control-plane").setUrl("http://localhost:1")));
    config.setDiscovery(new Config.DiscoveryConfig().setService("control-plane").setResource("discovery.tar.gz"));
    final PluginManager manager =
        new PluginManager.Builder().withId("test").withStore(new InMem()).withConfig(config).withLogger(new Logger.StandardLogger()).build();

    final Plugin initialized = plugin.get().initialize(manager);

    assertDoesNotThrow(initialized::stop);
  }

  private static final class TestPlugin implements Plugin {
    private final Throwable failure;
    private final boolean failInitialize;
    private final boolean reportError;
    private PluginManager manager;
    private int stops;

    private TestPlugin(Throwable failure, boolean failInitialize, boolean reportError) {
      this.failure = failure;
      this.failInitialize = failInitialize;
      this.reportError = reportError;
    }

    static TestPlugin healthy() {
      return new TestPlugin(null, false, false);
    }

    static TestPlugin failingToInitialize(RuntimeException failure) {
      return new TestPlugin(failure, true, false);
    }

    static TestPlugin failingToStart(RuntimeException failure) {
      return new TestPlugin(failure, false, false);
    }

    static TestPlugin failingToStartSneakily(Throwable failure) {
      return new TestPlugin(failure, false, false);
    }

    static TestPlugin reportingError() {
      return new TestPlugin(null, false, true);
    }

    int stops() {
      return stops;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneakyThrow(Throwable throwable) throws T {
      throw (T) throwable;
    }

    @Override
    public Set<String> validate(PluginManager manager) {
      return Set.of();
    }

    @Override
    public Plugin initialize(PluginManager manager) {
      if (failInitialize) {
        sneakyThrow(failure);
      }
      this.manager = manager;
      return this;
    }

    @Override
    public void start() {
      if (failure != null) {
        sneakyThrow(failure);
      }
      if (reportError) {
        manager.updatePluginStatus("erroring", PluginManager.Status.ERROR);
      }
    }

    @Override
    public void stop() {
      stops++;
    }
  }
}
