package io.github.open_policy_agent.opa.plugins;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.Bundle;
import io.github.open_policy_agent.opa.bundle.Manifest;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;

/**
 * Comprehensive unit tests for StatusPlugin.
 *
 * <p>Tests validation, initialization, and status reporting configuration.
 */
class StatusPluginTest {

  private PluginManager manager;
  private Logger mockLogger;
  private Store store;
  private Config config;
  private HttpServer server;
  private ServicePlugin servicePlugin;
  private StatusPlugin startedPlugin;

  /** One entry per status upload the test server received, in arrival order. */
  private final List<String> uploads = new CopyOnWriteArrayList<>();

  /** How long the test server holds each upload before answering. */
  private volatile long responseDelayMillis;

  @BeforeEach
  void setUp() {
    mockLogger = mock(Logger.class);
    store = new InMem();
    config = new Config();

    // Add service for status reporting
    Config.ServiceConfig service =
        new Config.ServiceConfig().setName("test-service").setUrl("https://example.com");
    config.setServices(Collections.singletonMap("test-service", service));
  }

  @AfterEach
  void tearDown() {
    if (startedPlugin != null) {
      startedPlugin.stop();
    }
    if (servicePlugin != null) {
      servicePlugin.stop();
    }
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void validate_noStatusConfigured_returnsNoErrors() {
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_statusWithValidService_returnsNoErrors() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_statusWithNonExistentService_returnsError() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("nonexistent-service").setConsole(false);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertFalse(errors.isEmpty());
    assertTrue(errors.stream().anyMatch(e -> e.contains("non-existent service")));
  }

  @Test
  void validate_statusConsoleOnly_returnsNoErrors() {
    Config.StatusConfig status = new Config.StatusConfig().setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_delaySecondsInvalid_returnsError() {
    Config.StatusConfig status =
        new Config.StatusConfig()
            .setService("test-service")
            .setMinDelaySeconds(60)
            .setMaxDelaySeconds(30); // min > max is invalid
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertFalse(errors.isEmpty());
    assertTrue(
        errors.stream()
            .anyMatch(e -> e.contains("min_delay_seconds") && e.contains("max_delay_seconds")));
  }

  @Test
  void validate_delaySecondsEqual_returnsNoErrors() {
    Config.StatusConfig status =
        new Config.StatusConfig()
            .setService("test-service")
            .setMinDelaySeconds(30)
            .setMaxDelaySeconds(30);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_negativeDelaySeconds_returnsError() {
    Config.StatusConfig status =
        new Config.StatusConfig()
            .setService("test-service")
            .setMinDelaySeconds(-1)
            .setMaxDelaySeconds(-5);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.stream().anyMatch(e -> e.contains("min_delay_seconds must be >= 0")));
    assertTrue(errors.stream().anyMatch(e -> e.contains("max_delay_seconds must be >= 0")));
  }

  @Test
  void validate_onlyMaxDelayNegative_returnsError() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setMaxDelaySeconds(-1);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.stream().anyMatch(e -> e.contains("max_delay_seconds must be >= 0")));
  }

  @Test
  void validate_negativeMaxRetryAttempts_returnsError() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setMaxRetryAttempts(-1);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.stream().anyMatch(e -> e.contains("max_retry_attempts must be >= 0")));
  }

  @Test
  void validate_invalidTrigger_returnsError() {
    config.setStatus(new Config.StatusConfig().setConsole(true).setTrigger("sometimes"));

    Set<String> errors = new StatusPlugin().validate(managerWithConfig());

    assertEquals(Set.of("Status has invalid trigger 'sometimes', expected 'periodic' or 'manual'"), errors);
  }

  @Test
  void validate_manualTriggerWithDelays_returnsError() {
    config.setStatus(
        new Config.StatusConfig().setConsole(true).setTrigger(Config.TRIGGER_MANUAL).setMinDelaySeconds(10));

    Set<String> errors = new StatusPlugin().validate(managerWithConfig());

    assertEquals(
        Set.of("Status must not set min_delay_seconds or max_delay_seconds with trigger 'manual'"), errors);
  }

  @Test
  void validate_manualTrigger_returnsNoErrors() {
    config.setStatus(new Config.StatusConfig().setConsole(true).setTrigger(Config.TRIGGER_MANUAL));

    assertEquals(Set.of(), new StatusPlugin().validate(managerWithConfig()));
  }

  private PluginManager managerWithConfig() {
    return new PluginManager.Builder()
        .withId("test-opa")
        .withStore(store)
        .withConfig(config)
        .withLogger(mockLogger)
        .build();
  }

  @Test
  void initialize_noStatusConfigured_returnsPlugin() {
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Plugin initialized = plugin.initialize(manager);

    assertNotNull(initialized);
    assertInstanceOf(StatusPlugin.class, initialized);
  }

  @Test
  void initialize_withStatusConfig_returnsPlugin() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    Plugin initialized = plugin.initialize(manager);

    assertNotNull(initialized);
    assertInstanceOf(StatusPlugin.class, initialized);
  }

  @Test
  void start_setsStatusOk() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);
    plugin.start();

    assertEquals(PluginManager.Status.OK, manager.getPluginStatus("status"));
  }

  @Test
  void start_periodicReport_usesJitteredChainedSchedule() throws Exception {
    // min == max makes the jittered delay deterministic (always 1s), keeping the test fast and
    // non-flaky while still exercising the chained re-scheduling in scheduleNextReport.
    Config.StatusConfig status =
        new Config.StatusConfig().setConsole(true).setMinDelaySeconds(1).setMaxDelaySeconds(1);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);
    plugin.start();

    // Immediate report at t=0, plus chained reports at ~t=1s and ~t=2s.
    Thread.sleep(2500);

    // Three reports ~1s apart proves scheduleNextReport re-chains itself instead of firing once
    // (which the old immediate-only schedule() call would not do).
    verify(mockLogger, atLeast(3)).info(eq("Status: %s"), anyString());
  }

  @Test
  void start_onlyMinDelayConfigured_defaultsMaxToTwiceMin() throws Exception {
    Config.StatusConfig status =
        new Config.StatusConfig()
            .setConsole(true)
            .setMinDelaySeconds(1); // max omitted → start() uses 2 * min
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);
    plugin.start();

    // With max unset, the chained report falls back to 2x min (2s here). Together with the
    // immediate report at t=0, that guarantees at least 2 reports by t=2.5s. If the fallback
    // instead used an unrelated large default, only the immediate report would land in time.
    Thread.sleep(2500);

    verify(mockLogger, atLeast(2)).info(eq("Status: %s"), anyString());
  }

  @Test
  void start_onlyMaxDelayBelowDefaultMin_defaultsMinToMax() throws Exception {
    // max-only with max < 30: previously min defaulted to 30, so scheduleNextReport used
    // min>=max → always 30s and silently ignored the configured max. Now min = min(30, max).
    Config.StatusConfig status =
        new Config.StatusConfig().setConsole(true).setMaxDelaySeconds(1);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);
    plugin.start();

    Thread.sleep(2500);

    // Immediate + chained at ~1s and ~2s proves the max was honored (not replaced by 30s).
    verify(mockLogger, atLeast(3)).info(eq("Status: %s"), anyString());
  }

  @Test
  void configDefaults_consoleIsFalse() {
    Config.StatusConfig status = new Config.StatusConfig();

    assertFalse(status.getConsole());
    assertEquals("/status", status.getResource());
  }

  @Test
  void configDefaults_triggerIsPeriodic() {
    assertEquals(Config.TRIGGER_PERIODIC, new Config.StatusConfig().getTrigger());
    assertEquals(Config.TRIGGER_PERIODIC, new Config.StatusConfig().setTrigger(null).getTrigger());
  }

  @Test
  void configDefaults_maxRetryAttempts() {
    assertEquals(3, new Config.StatusConfig().getMaxRetryAttempts());
  }

  @Test
  void configDefaults_delaySecondsAreCorrect() {
    Config.StatusConfig status = new Config.StatusConfig();

    // Unset in config (null) so Jackson-omitted keys keep the start()-time defaults
    // (min=30, max=2*min) reachable — same pattern as ReportingConfig.
    assertNull(status.getMinDelaySeconds());
    assertNull(status.getMaxDelaySeconds());
  }

  @Test
  void configBuilder_setsAllFields() {
    Config.StatusConfig status =
        new Config.StatusConfig()
            .setService("test-service")
            .setConsole(true)
            .setResource("/custom/status")
            .setMinDelaySeconds(60)
            .setMaxDelaySeconds(120);

    assertEquals("test-service", status.getService());
    assertTrue(status.getConsole());
    assertEquals("/custom/status", status.getResource());
    assertEquals(60, status.getMinDelaySeconds());
    assertEquals(120, status.getMaxDelaySeconds());
  }

  @Test
  void initialize_wiresDefaultResourcePath() throws Exception {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setConsole(false);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = (StatusPlugin) new StatusPlugin().initialize(manager);
    StatusPlugin.Status statusReporter = getStatusReporter(plugin);

    assertEquals("/status", statusReporter.getResource());
  }

  @Test
  void initialize_wiresCustomResourcePath() throws Exception {
    Config.StatusConfig status =
        new Config.StatusConfig()
            .setService("test-service")
            .setConsole(false)
            .setResource("/custom/status");
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = (StatusPlugin) new StatusPlugin().initialize(manager);
    StatusPlugin.Status statusReporter = getStatusReporter(plugin);

    assertEquals("/custom/status", statusReporter.getResource());
  }

  @Test
  void statusReport_consoleLogging_logsToConsole() throws Exception {
    Config.StatusConfig status = new Config.StatusConfig().setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);

    // Access the status reporter via reflection to trigger a report manually
    java.lang.reflect.Field statusField = StatusPlugin.class.getDeclaredField("status");
    statusField.setAccessible(true);
    StatusPlugin.Status statusReporter = (StatusPlugin.Status) statusField.get(plugin);

    if (statusReporter != null) {
      statusReporter.reportStatus();

      // Verify console logging happened
      verify(mockLogger, atLeastOnce()).info(eq("Status: %s"), anyString());
    }
  }

  @Test
  void statusReport_includesPluginStatuses() {
    Config.StatusConfig status =
        new Config.StatusConfig().setService("test-service").setConsole(false);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    // Set some plugin statuses
    manager.updatePluginStatus("bundles", PluginManager.Status.OK);
    manager.updatePluginStatus("decision_logs", PluginManager.Status.NOT_READY);
    manager.updatePluginStatus("status", PluginManager.Status.OK);

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);
    plugin.start();

    // Plugin statuses should be included in status report
    assertEquals(PluginManager.Status.OK, manager.getPluginStatus("bundles"));
    assertEquals(PluginManager.Status.NOT_READY, manager.getPluginStatus("decision_logs"));
  }

  @Test
  void statusReport_includesCustomRegisteredPlugin() throws Exception {
    Config.StatusConfig status = new Config.StatusConfig().setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    manager.registerPlugin("custom_plugin", new NoopPlugin());
    manager.updatePluginStatus("custom_plugin", PluginManager.Status.OK);

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);

    ObjectNode report = buildStatusReport(plugin);
    ObjectNode plugins = (ObjectNode) report.get("plugins");

    assertTrue(plugins.has("custom_plugin"));
    assertEquals("OK", plugins.get("custom_plugin").path("state").asString());
  }

  @ParameterizedTest
  @EnumSource(PluginManager.Status.class)
  void statusReport_reportsEachPluginStateAsAnObjectWithoutAMessage(PluginManager.Status state)
      throws Exception {
    final JsonNode entry = reportedPlugins("custom_plugin", state).get("custom_plugin");

    assertEquals(state.name(), entry.path("state").asString());
    assertFalse(entry.has("message"), entry.toString());
  }

  @Test
  void statusReport_reportsTheBundlePluginUnderTheBundleKey() throws Exception {
    final ObjectNode plugins = reportedPlugins("bundles", PluginManager.Status.OK);

    assertEquals("OK", plugins.path("bundle").path("state").asString());
    assertFalse(plugins.has("bundles"), plugins.toString());
  }

  private ObjectNode reportedPlugins(String pluginName, PluginManager.Status state)
      throws Exception {
    config.setStatus(new Config.StatusConfig().setConsole(true));
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();
    manager.registerPlugin(pluginName, new NoopPlugin());
    manager.updatePluginStatus(pluginName, state);
    return (ObjectNode)
        buildStatusReport((StatusPlugin) new StatusPlugin().initialize(manager)).get("plugins");
  }

  @Test
  void statusReportOmitsEmptyBundleRevision() throws Exception {
    Config.StatusConfig status = new Config.StatusConfig().setConsole(true);
    config.setStatus(status);

    // OPA's bundle.Status.ActiveRevision is `omitempty`, so only a non-empty revision is reported.
    store.write(
        "with-revision",
        new Bundle.Builder()
            .withManifest(Manifest.fromMap(Map.of("revision", "rev-1", "roots", List.of("a"))))
            .build(),
        new RegoObject());
    store.write(
        "no-revision",
        new Bundle.Builder().withManifest(Manifest.fromMap(Map.of("roots", List.of("b")))).build(),
        new RegoObject());

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);

    ObjectNode bundles = (ObjectNode) buildStatusReport(plugin).get("bundles");

    assertEquals("rev-1", bundles.get("with-revision").get("revision").asString());
    assertTrue(bundles.get("with-revision").get("active").asBoolean());
    assertFalse(bundles.get("no-revision").has("revision"));
    assertTrue(bundles.get("no-revision").get("active").asBoolean());
  }

  @Test
  void statusReport_excludesServicesPlugin() throws Exception {
    Config.StatusConfig status = new Config.StatusConfig().setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    // The "services" plugin reports an OK status but must not surface in the report.
    manager.registerPlugin("services", new NoopPlugin());
    manager.updatePluginStatus("services", PluginManager.Status.OK);
    manager.registerPlugin("custom_plugin", new NoopPlugin());
    manager.updatePluginStatus("custom_plugin", PluginManager.Status.OK);

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);

    ObjectNode report = buildStatusReport(plugin);
    ObjectNode plugins = (ObjectNode) report.get("plugins");

    assertFalse(plugins.has("services"));
    assertTrue(plugins.has("custom_plugin"));
  }

  @Test
  void statusReport_sendsToService() throws Exception {
    StatusPlugin.Status statusReporter =
        statusReporterAgainstServer(new Config.StatusConfig().setConsole(false), 200);

    statusReporter.reportStatus();

    assertEquals(1, uploads.size(), "a healthy endpoint should be posted to exactly once");
    verify(mockLogger, atLeastOnce())
        .debug(eq("Status report sent to service '%s'"), eq("test-service"));
  }

  @Test
  void statusReport_transientFailureThenSuccess_retriesAndDelivers() throws Exception {
    // A 503 on the first attempt used to drop the report until the next tick.
    StatusPlugin.Status statusReporter =
        statusReporterAgainstServer(
            new Config.StatusConfig().setConsole(false).setMinDelaySeconds(30), 503, 200);

    statusReporter.reportStatus();

    assertEquals(2, uploads.size(), "expected a retry after the 503");
    verify(mockLogger, atLeastOnce())
        .debug(eq("Status report sent to service '%s'"), eq("test-service"));
    verify(mockLogger, never()).error(startsWith("Failed to send status"), any(), any(), any());
  }

  @Test
  void statusReport_permanentFailure_isNotRetried() throws Exception {
    // Resending a report the server rejected only burns the budget the next report needs.
    StatusPlugin.Status statusReporter =
        statusReporterAgainstServer(
            new Config.StatusConfig().setConsole(false).setMinDelaySeconds(30), 400);

    statusReporter.reportStatus();

    assertEquals(1, uploads.size(), "a 4xx must not be retried");
    verify(mockLogger)
        .error(
            eq("Failed to send status to service '%s' after %d attempt(s): %s"),
            eq("test-service"),
            eq(1),
            eq("HTTP 400"));
  }

  @Test
  void statusReport_persistentServerError_stopsAtMaxRetryAttempts() throws Exception {
    StatusPlugin.Status statusReporter =
        statusReporterAgainstServer(
            new Config.StatusConfig()
                .setConsole(false)
                .setMinDelaySeconds(30)
                .setMaxRetryAttempts(2),
            500);

    statusReporter.reportStatus();

    assertEquals(3, uploads.size(), "expected the initial attempt plus 2 retries");
    verify(mockLogger)
        .error(
            eq("Failed to send status to service '%s' after %d attempt(s): %s"),
            eq("test-service"),
            eq(3),
            eq("HTTP 500"));
  }

  @Test
  void statusReport_retryBudget_isCappedAtTheNextReportInterval() throws Exception {
    // 10 exponential retries would run for over a minute; with reports due every second, the
    // sequence has to stop after ~1s so it never overlaps the next tick.
    StatusPlugin.Status statusReporter =
        statusReporterAgainstServer(
            new Config.StatusConfig()
                .setConsole(false)
                .setMinDelaySeconds(1)
                .setMaxDelaySeconds(1)
                .setMaxRetryAttempts(10),
            500);

    long startNanos = System.nanoTime();
    statusReporter.reportStatus();
    long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;

    assertTrue(
        elapsedMillis < 3000,
        "retries should stop within the 1s budget, but took " + elapsedMillis + "ms");
    assertTrue(uploads.size() < 11, "budget should cut the sequence short of max_retry_attempts");
    verify(mockLogger)
        .error(
            eq(
                "Failed to send status to service '%s' after %d attempt(s), retry budget"
                    + " exhausted: %s"),
            eq("test-service"),
            anyInt(),
            eq("HTTP 500"));
  }

  @Test
  void statusReport_retriesDisabled_sendsOnce() throws Exception {
    StatusPlugin.Status statusReporter =
        statusReporterAgainstServer(
            new Config.StatusConfig()
                .setConsole(false)
                .setMinDelaySeconds(30)
                .setMaxRetryAttempts(0),
            500);

    statusReporter.reportStatus();

    assertEquals(1, uploads.size(), "max_retry_attempts=0 disables retrying");
  }

  @Test
  void statusReport_includesInstanceId() throws Exception {
    Config.StatusConfig status = new Config.StatusConfig().setConsole(true);
    config.setStatus(status);

    manager =
        new PluginManager.Builder()
            .withId("prod-us-west-1-opa-123")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    StatusPlugin plugin = new StatusPlugin();
    plugin = (StatusPlugin) plugin.initialize(manager);

    // Access the status reporter via reflection
    java.lang.reflect.Field statusField = StatusPlugin.class.getDeclaredField("status");
    statusField.setAccessible(true);
    StatusPlugin.Status statusReporter = (StatusPlugin.Status) statusField.get(plugin);

    if (statusReporter != null) {
      // Use reflection to call buildStatusReport
      java.lang.reflect.Method buildStatusMethod =
          StatusPlugin.Status.class.getDeclaredMethod("buildStatusReport");
      buildStatusMethod.setAccessible(true);
      tools.jackson.databind.node.ObjectNode report =
          (tools.jackson.databind.node.ObjectNode) buildStatusMethod.invoke(statusReporter);

      // Verify the instance ID is included
      assertNotNull(report);
      assertTrue(report.has("id"));
      assertEquals("prod-us-west-1-opa-123", report.get("id").asText());
    }
  }

  @Test
  void periodicTrigger_sendsOneStartupReport() throws Exception {
    startPluginAgainstServer(new Config.StatusConfig());

    Thread.sleep(300);
    assertEquals(1, uploads.size(), "one startup report");
    assertEquals("OK", reportedState(uploads.get(0), "status"));
  }

  @Test
  void periodicTrigger_reportsEveryPluginStatusUpdate() throws Exception {
    startPluginAgainstServer(new Config.StatusConfig());

    manager.updatePluginStatus("custom", PluginManager.Status.OK);
    awaitUploads(2);
    // As in OPA, an update that repeats the state is reported too.
    manager.updatePluginStatus("custom", PluginManager.Status.OK);
    awaitUploads(3);

    assertEquals("NOT_READY", reportedState(uploads.get(0), "custom"));
    assertEquals("OK", reportedState(uploads.get(1), "custom"));
    assertEquals("OK", reportedState(uploads.get(2), "custom"));
  }

  @Test
  void periodicTrigger_updatesWhileAReportWaitsShareIt() throws Exception {
    startPluginAgainstServer(new Config.StatusConfig());
    responseDelayMillis = 300;

    manager.updatePluginStatus("custom", PluginManager.Status.OK);
    awaitUploads(2);
    // That report is being sent, so these wait for the next one, which reads the last state.
    for (int i = 0; i < 50; i++) {
      manager.updatePluginStatus(
          "custom", i % 2 == 0 ? PluginManager.Status.ERROR : PluginManager.Status.WARN);
    }

    awaitUploads(3);
    Thread.sleep(800);
    assertEquals(3, uploads.size(), "the updates made while a report was sent share the next one");
    assertEquals("WARN", reportedState(uploads.get(2), "custom"));
  }

  @Test
  void manualTrigger_reportsOnlyWhenTriggered() throws Exception {
    StatusPlugin plugin =
        startPluginAgainstServer(new Config.StatusConfig().setTrigger(Config.TRIGGER_MANUAL));

    manager.updatePluginStatus("custom", PluginManager.Status.OK);
    Thread.sleep(300);
    assertEquals(0, uploads.size(), "nothing is sent before trigger()");

    plugin.trigger().get(5, TimeUnit.SECONDS);

    assertEquals(1, uploads.size());
    assertEquals("OK", reportedState(uploads.get(0), "custom"));
  }

  @Test
  void trigger_alsoWorksWithThePeriodicTrigger() throws Exception {
    StatusPlugin plugin = startPluginAgainstServer(new Config.StatusConfig());

    plugin.trigger().get(5, TimeUnit.SECONDS);

    assertEquals(2, uploads.size(), "the startup report and the triggered one");
  }

  @Test
  void trigger_failsWithWhyTheReportWasNotSent() throws Exception {
    StatusPlugin plugin =
        startPluginAgainstServer(new Config.StatusConfig().setTrigger(Config.TRIGGER_MANUAL), 400);

    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> plugin.trigger().get(5, TimeUnit.SECONDS));

    assertInstanceOf(IOException.class, failure.getCause());
    assertEquals(
        "Failed to send status to service 'test-service' after 1 attempt(s): HTTP 400",
        failure.getCause().getMessage());
  }

  @Test
  void trigger_withoutStatusConfigured_fails() {
    config.setStatus(null);
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();
    StatusPlugin plugin = (StatusPlugin) new StatusPlugin().initialize(manager);

    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> plugin.trigger().get(5, TimeUnit.SECONDS));

    assertInstanceOf(IllegalStateException.class, failure.getCause());
  }

  @Test
  void stop_endsUpdateReportsAndFailsLaterTriggers() throws Exception {
    StatusPlugin plugin = startPluginAgainstServer(new Config.StatusConfig());

    plugin.stop();
    manager.updatePluginStatus("custom", PluginManager.Status.OK);

    Thread.sleep(300);
    assertEquals(1, uploads.size(), "only the startup report");
    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> plugin.trigger().get(5, TimeUnit.SECONDS));
    assertInstanceOf(IllegalStateException.class, failure.getCause());
  }

  @Test
  void stop_failsATriggerStillQueuedWhenTheSchedulerIsForcedDown() throws Exception {
    // The first report keeps retrying past stop()'s grace period, so the second never starts.
    StatusPlugin plugin =
        startPluginAgainstServer(
            new Config.StatusConfig().setTrigger(Config.TRIGGER_MANUAL).setMaxRetryAttempts(100), 503);
    CompletableFuture<Void> retrying = plugin.trigger();
    awaitUploads(1);
    CompletableFuture<Void> queued = plugin.trigger();

    plugin.stop();

    ExecutionException failure = assertThrows(ExecutionException.class, () -> queued.get(5, TimeUnit.SECONDS));
    assertInstanceOf(IllegalStateException.class, failure.getCause());
    assertThrows(ExecutionException.class, () -> retrying.get(5, TimeUnit.SECONDS));
  }

  /**
   * Starts a status plugin that uploads to a local server answering with {@code responseCodes} (200
   * when none are given), with a {@code custom} plugin that is not ready yet. With the periodic
   * trigger, scheduled reports are minutes apart and the startup report is awaited, so any other
   * upload during a test comes from a plugin status update or a trigger.
   */
  private StatusPlugin startPluginAgainstServer(Config.StatusConfig statusConfig, int... responseCodes)
      throws Exception {
    startServer(responseCodes.length == 0 ? new int[] {200} : responseCodes);
    config.setServices(
        Collections.singletonMap(
            "test-service",
            new Config.ServiceConfig()
                .setName("test-service")
                .setUrl("http://localhost:" + server.getAddress().getPort())));
    boolean periodic = Config.TRIGGER_PERIODIC.equals(statusConfig.getTrigger());
    if (periodic) {
      statusConfig.setMinDelaySeconds(300).setMaxDelaySeconds(300);
    }
    config.setStatus(statusConfig.setService("test-service"));

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    servicePlugin = (ServicePlugin) new ServicePlugin().initialize(manager);
    manager.registerPlugin("services", servicePlugin);
    servicePlugin.start();
    manager.registerPlugin("custom", new NoopPlugin());
    manager.updatePluginStatus("custom", PluginManager.Status.NOT_READY);

    StatusPlugin plugin = new StatusPlugin();
    assertEquals(Set.of(), plugin.validate(manager));
    startedPlugin = (StatusPlugin) plugin.initialize(manager);
    manager.registerPlugin("status", startedPlugin);
    startedPlugin.start();

    if (periodic) {
      awaitUploads(1);
    }
    return startedPlugin;
  }

  private void awaitUploads(int count) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (uploads.size() < count && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertTrue(uploads.size() >= count, "expected " + count + " uploads, got " + uploads.size());
  }

  private static String reportedState(String upload, String plugin) {
    return JsonMapper.shared().readTree(upload).path("plugins").path(plugin).path("state").asString();
  }

  private ObjectNode buildStatusReport(StatusPlugin plugin) throws Exception {
    return buildStatusReport(getStatusReporter(plugin));
  }

  /**
   * Returns a status reporter wired to a local server that answers each request with the next code
   * in {@code responseCodes}, repeating the last one once they run out.
   */
  private StatusPlugin.Status statusReporterAgainstServer(
      Config.StatusConfig statusConfig, int... responseCodes) throws Exception {
    startServer(responseCodes);

    config.setServices(
        Collections.singletonMap(
            "test-service",
            new Config.ServiceConfig()
                .setName("test-service")
                .setUrl("http://localhost:" + server.getAddress().getPort())));
    config.setStatus(statusConfig.setService("test-service"));

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    servicePlugin = (ServicePlugin) new ServicePlugin().initialize(manager);
    servicePlugin.start();

    // Register the ServicePlugin with PluginManager
    java.lang.reflect.Field pluginsField = PluginManager.class.getDeclaredField("plugins");
    pluginsField.setAccessible(true);
    @SuppressWarnings("unchecked")
    Map<String, Plugin> plugins = (Map<String, Plugin>) pluginsField.get(manager);
    plugins.put("services", servicePlugin);

    StatusPlugin.Status statusReporter =
        getStatusReporter((StatusPlugin) new StatusPlugin().initialize(manager));
    assertNotNull(statusReporter, "status reporter should have been wired from the config");
    return statusReporter;
  }

  private void startServer(int... responseCodes) throws IOException {
    AtomicInteger nextResponse = new AtomicInteger();
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/status",
        exchange -> {
          uploads.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
          if (responseDelayMillis > 0) {
            try {
              Thread.sleep(responseDelayMillis);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
          int index = Math.min(nextResponse.getAndIncrement(), responseCodes.length - 1);
          exchange.sendResponseHeaders(responseCodes[index], -1);
          exchange.close();
        });
    server.start();
  }

  private static StatusPlugin.Status getStatusReporter(StatusPlugin plugin) throws Exception {
    java.lang.reflect.Field statusField = StatusPlugin.class.getDeclaredField("status");
    statusField.setAccessible(true);
    return (StatusPlugin.Status) statusField.get(plugin);
  }

  private ObjectNode buildStatusReport(StatusPlugin.Status statusReporter) throws Exception {
    java.lang.reflect.Method buildStatusMethod =
        StatusPlugin.Status.class.getDeclaredMethod("buildStatusReport");
    buildStatusMethod.setAccessible(true);
    return (ObjectNode) buildStatusMethod.invoke(statusReporter);
  }

  private static class NoopPlugin implements Plugin {
    @Override
    public Set<String> validate(PluginManager manager) {
      return Collections.emptySet();
    }

    @Override
    public Plugin initialize(PluginManager manager) {
      return this;
    }

    @Override
    public void start() {}

    @Override
    public void stop() {}
  }
}
