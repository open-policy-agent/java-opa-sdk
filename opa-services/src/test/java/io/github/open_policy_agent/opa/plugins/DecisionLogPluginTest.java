package io.github.open_policy_agent.opa.plugins;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.Bundle;
import io.github.open_policy_agent.opa.bundle.Manifest;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.metrics.Metrics;
import io.github.open_policy_agent.opa.metrics.SimpleMetrics;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;

/**
 * Comprehensive unit tests for DecisionLogPlugin.
 *
 * <p>Tests validation, initialization, and decision logging configuration.
 */
class DecisionLogPluginTest {

  private PluginManager manager;
  private Logger mockLogger;
  private Store store;
  private Config config;
  private ObjectMapper mapper;

  @BeforeEach
  void setUp() {
    mockLogger = mock(Logger.class);
    store = new InMem();
    config = new Config();
    mapper = new ObjectMapper();

    // Add service for decision logs
    Config.ServiceConfig service =
        new Config.ServiceConfig().setName("test-service").setUrl("https://example.com");
    config.setServices(Collections.singletonMap("test-service", service));
  }

  @Test
  void validate_noDecisionLogsConfigured_returnsNoErrors() {
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_decisionLogsWithValidService_returnsNoErrors() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setService("test-service")
            .setConsole(true)
            .setResource("/logs");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_decisionLogsWithNonExistentService_returnsError() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setService("nonexistent-service").setResource("/logs");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertFalse(errors.isEmpty());
    assertTrue(errors.stream().anyMatch(e -> e.contains("non-existent service")));
  }

  @Test
  void validate_maxOnlyBelowDefaultMin_returnsError() {
    // max_delay_seconds: 120 alone would default min to 300 → effective min > max
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setService("test-service").setMaxDelaySeconds(120);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertFalse(errors.isEmpty());
    assertTrue(
        errors.stream()
            .anyMatch(
                e ->
                    e.contains("min_delay_seconds")
                        && e.contains("cannot be greater than max_delay_seconds")));
  }

  @Test
  void validate_minOnly_defaultsMaxToTwiceMin_returnsNoErrors() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setService("test-service").setMinDelaySeconds(60);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void validate_decisionLogsConsoleOnly_returnsNoErrors() {
    Config.DecisionLogsConfig decisionLogs = new Config.DecisionLogsConfig().setConsole(true);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertTrue(errors.isEmpty());
  }

  @Test
  void initialize_noDecisionLogsConfigured_returnsPlugin() {
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Plugin initialized = plugin.initialize(manager);

    assertNotNull(initialized);
    assertInstanceOf(DecisionLogPlugin.class, initialized);
  }

  @Test
  void initialize_withDecisionLogsConfig_returnsPlugin() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setService("test-service")
            .setConsole(true)
            .setResource("/logs")
            .setMinDelaySeconds(300)
            .setMaxDelaySeconds(600);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Plugin initialized = plugin.initialize(manager);

    assertNotNull(initialized);
    assertInstanceOf(DecisionLogPlugin.class, initialized);
  }

  @Test
  void initialize_withReportingConfig_returnsPlugin() {
    Config.ReportingConfig reporting =
        new Config.ReportingConfig()
            .setMinDelaySeconds(300)
            .setMaxDelaySeconds(600)
            .setUploadSizeLimitBytes(32768L)
            .setBufferSizeLimitEvents(10000);

    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setService("test-service").setReporting(reporting);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Plugin initialized = plugin.initialize(manager);

    assertNotNull(initialized);
    assertInstanceOf(DecisionLogPlugin.class, initialized);
  }

  @Test
  void start_setsStatusOk() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setService("test-service").setConsole(true);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    assertEquals(PluginManager.Status.OK, manager.getPluginStatus("decision_logs"));
  }

  @Test
  void configDefaults_areCorrect() {
    Config.DecisionLogsConfig decisionLogs = new Config.DecisionLogsConfig();

    assertFalse(decisionLogs.getConsole());
    assertEquals("system/log/mask", decisionLogs.getMaskDecision());
    assertEquals("system/log/drop", decisionLogs.getDropDecision());
    assertEquals(300, decisionLogs.getMinDelaySeconds());
    assertEquals(600, decisionLogs.getMaxDelaySeconds());
    assertEquals("/logs", decisionLogs.getResource());
  }

  @Test
  void configBuilder_setsAllFields() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setService("test-service")
            .setConsole(true)
            .setResource("/custom/logs")
            .setMaskDecision("custom/mask")
            .setDropDecision("custom/drop")
            .setMinDelaySeconds(60)
            .setMaxDelaySeconds(120);

    assertEquals("test-service", decisionLogs.getService());
    assertTrue(decisionLogs.getConsole());
    assertEquals("/custom/logs", decisionLogs.getResource());
    assertEquals("custom/mask", decisionLogs.getMaskDecision());
    assertEquals("custom/drop", decisionLogs.getDropDecision());
    assertEquals(60, decisionLogs.getMinDelaySeconds());
    assertEquals(120, decisionLogs.getMaxDelaySeconds());
  }

  @Test
  void reportingConfigDefaults_areCorrect() {
    Config.ReportingConfig reporting = new Config.ReportingConfig();

    assertEquals(10000, reporting.getBufferSizeLimitEvents());
  }

  @Test
  void reportingConfigBuilder_setsAllFields() {
    Config.ReportingConfig reporting =
        new Config.ReportingConfig()
            .setMinDelaySeconds(300)
            .setMaxDelaySeconds(600)
            .setUploadSizeLimitBytes(65536L)
            .setBufferSizeLimitEvents(20000);

    assertEquals(300, reporting.getMinDelaySeconds());
    assertEquals(600, reporting.getMaxDelaySeconds());
    assertEquals(65536L, reporting.getUploadSizeLimitBytes());
    assertEquals(20000, reporting.getBufferSizeLimitEvents());
  }

  @Test
  void logDecision_addsEventToBuffer() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(false).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    // Get the decision logs instance
    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();
    assertNotNull(decisionLogger);

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "alice");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    // Log a decision
    decisionLogger.logDecision(
        "decision-123", input, result, "data.authz.allow", null, 0, null, null);

    // We can't directly verify the buffer, but we can verify no errors occurred
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void logDecision_consoleEnabled_logsToConsole() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(true).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "bob");
    JsonNode result = mapper.createObjectNode().put("allow", false);

    // Log a decision
    decisionLogger.logDecision(
        "decision-456", input, result, "data.authz.allow", null, 0, null, null);

    // Verify console logging happened
    verify(mockLogger, atLeastOnce()).info(eq("Decision: %s"), anyString());
  }

  @Test
  void logDecisionOmitsEmptyBundleRevision() throws Exception {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(true).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    // OPA's BundleInfoV1.Revision is `omitempty`, so only a non-empty revision is logged.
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

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    JsonNode input = mapper.createObjectNode().put("user", "dave");
    JsonNode result = mapper.createObjectNode().put("allow", true);
    plugin
        .getDecisionLogs()
        .logDecision("decision-789", input, result, "data.authz.allow", null, 0, null, null);

    ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
    verify(mockLogger).info(eq("Decision: %s"), captor.capture());
    JsonNode bundles = mapper.readTree(captor.getValue()).get("bundles");

    assertEquals("rev-1", bundles.get("with-revision").get("revision").asString());
    assertTrue(bundles.has("no-revision"));
    assertFalse(bundles.get("no-revision").has("revision"));
  }

  @Test
  void logDecision_bufferLimitReached_triggersFlush() {
    Config.ReportingConfig reporting =
        new Config.ReportingConfig().setBufferSizeLimitEvents(2); // Small buffer for testing

    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setConsole(false)
            .setService("test-service")
            .setReporting(reporting);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "charlie");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    // Log decisions to exceed buffer limit
    decisionLogger.logDecision(
        "decision-1", input, result, "data.authz.allow", null, 0, null, null);
    decisionLogger.logDecision(
        "decision-2", input, result, "data.authz.allow", null, 0, null, null);
    decisionLogger.logDecision(
        "decision-3", input, result, "data.authz.allow", null, 0, null, null);

    // Verify debug log for flush
    verify(mockLogger, timeout(2000).atLeastOnce())
        .debug(eq("Flushed %d decision log events"), anyInt());
  }

  @Test
  void validate_delaySecondsInvalid_returnsError() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setService("test-service")
            .setMinDelaySeconds(600)
            .setMaxDelaySeconds(300); // min > max is invalid
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertFalse(errors.isEmpty());
    assertTrue(
        errors.stream()
            .anyMatch(e -> e.contains("min_delay_seconds") && e.contains("max_delay_seconds")));
  }

  @Test
  void validate_reportingDelaySecondsInvalid_returnsError() {
    Config.ReportingConfig reporting =
        new Config.ReportingConfig()
            .setMinDelaySeconds(600)
            .setMaxDelaySeconds(300); // min > max is invalid

    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setService("test-service").setReporting(reporting);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    Set<String> errors = plugin.validate(manager);

    assertFalse(errors.isEmpty());
    assertTrue(
        errors.stream()
            .anyMatch(
                e ->
                    e.contains("reporting")
                        && e.contains("min_delay_seconds")
                        && e.contains("max_delay_seconds")));
  }

  @Test
  void start_periodicFlush_usesJitteredChainedSchedule() throws Exception {
    // min == max makes the jittered delay deterministic (always 1s), keeping the test fast and
    // non-flaky while still exercising the chained re-scheduling in scheduleNextFlush.
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setService("test-service")
            .setMinDelaySeconds(1)
            .setMaxDelaySeconds(1);
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();
    JsonNode input = mapper.createObjectNode().put("user", "eve");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    // Queue an event before each tick so the chained schedule has something to flush.
    decisionLogger.logDecision(
        "decision-a", input, result, "data.authz.allow", null, 0, null, null);
    Thread.sleep(1500);
    decisionLogger.logDecision(
        "decision-b", input, result, "data.authz.allow", null, 0, null, null);
    Thread.sleep(1500);

    // Two flushes ~1s apart proves scheduleNextFlush re-chains itself instead of firing once
    // (which scheduleAtFixedRate-based code would still do, but a one-shot schedule() would not).
    verify(mockLogger, atLeast(2)).debug(eq("Flushed %d decision log events"), anyInt());
  }

  @Test
  void start_onlyMinDelayConfigured_defaultsMaxToTwiceMin() throws Exception {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setService("test-service")
            .setMinDelaySeconds(1)
            .setMaxDelaySeconds(null); // only min provided
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();
    JsonNode input = mapper.createObjectNode().put("user", "frank");
    JsonNode result = mapper.createObjectNode().put("allow", true);
    decisionLogger.logDecision(
        "decision-c", input, result, "data.authz.allow", null, 0, null, null);

    // With max unset, start() falls back to 2x min (2s here). If the fallback instead used the
    // unrelated 300s plugin-level default, no flush would happen within this window.
    Thread.sleep(2500);

    verify(mockLogger, atLeastOnce()).debug(eq("Flushed %d decision log events"), anyInt());
  }

  @Test
  void decisionLogs_sendsToService() throws Exception {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig()
            .setConsole(false)
            .setService("test-service")
            .setResource("/custom/logs");
    config.setDecisionLogs(decisionLogs);

    final java.util.concurrent.atomic.AtomicInteger requests =
        new java.util.concurrent.atomic.AtomicInteger();
    final com.sun.net.httpserver.HttpServer server =
        com.sun.net.httpserver.HttpServer.create(
            new java.net.InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/custom/logs",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          requests.incrementAndGet();
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();
    config.setServices(
        Collections.singletonMap(
            "test-service",
            new Config.ServiceConfig()
                .setName("test-service")
                .setUrl("http://localhost:" + server.getAddress().getPort())));

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    // Initialize ServicePlugin first
    ServicePlugin servicePlugin = new ServicePlugin();
    servicePlugin = (ServicePlugin) servicePlugin.initialize(manager);
    servicePlugin.start();

    // Register the ServicePlugin with PluginManager
    java.lang.reflect.Field pluginsField = PluginManager.class.getDeclaredField("plugins");
    pluginsField.setAccessible(true);
    @SuppressWarnings("unchecked")
    java.util.Map<String, Plugin> plugins =
        (java.util.Map<String, Plugin>) pluginsField.get(manager);
    plugins.put("services", servicePlugin);

    // Initialize DecisionLogPlugin
    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "alice");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    // Log a decision
    decisionLogger.logDecision(
        "decision-123", input, result, "data.authz.allow", null, 0, null, null);

    // Manually trigger flush
    decisionLogger.flush();

    server.stop(0);
    assertEquals(1, requests.get());
    verify(mockLogger, atLeastOnce())
        .debug(eq("Sent %d decision logs to service '%s'"), eq(1), eq("test-service"));
  }

  @Test
  void decisionLogs_includesLabels() {
    // Add labels to config
    java.util.Map<String, String> labels = new java.util.HashMap<>();
    labels.put("environment", "test");
    labels.put("region", "us-west");
    config.setLabels(labels);

    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(false).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "bob");
    JsonNode result = mapper.createObjectNode().put("allow", false);

    // Log a decision
    decisionLogger.logDecision(
        "decision-456", input, result, "data.authz.allow", null, 0, null, null);

    // Labels should be included in the logged event (verified by no error)
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void decisionLogs_labelsCarryIdAndVersionAndConfiguredLabelsCannotOverrideThem() {
    config.setLabels(new java.util.HashMap<>(java.util.Map.of("region", "west", "id", "spoofed")));

    final JsonNode labels = loggedEvent().path("labels");

    assertEquals("west", labels.path("region").asString());
    assertEquals("test-opa", labels.path("id").asString());
    assertEquals(io.github.open_policy_agent.opa.SdkVersion.get(), labels.path("version").asString());
  }

  @Test
  void decisionLogs_labelsAreLoggedEvenWhenNoneAreConfigured() {
    final JsonNode labels = loggedEvent().path("labels");

    assertEquals("test-opa", labels.path("id").asString());
    assertTrue(labels.has("version"), labels.toString());
  }

  private JsonNode loggedEvent() {
    config.setDecisionLogs(new Config.DecisionLogsConfig().setConsole(true));
    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();
    final DecisionLogPlugin plugin = (DecisionLogPlugin) new DecisionLogPlugin().initialize(manager);
    plugin.start();
    plugin
        .getDecisionLogs()
        .logDecision(
            "d1",
            mapper.createObjectNode(),
            mapper.createObjectNode(),
            "data.authz.allow",
            null,
            0,
            null,
            null);

    final ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
    verify(mockLogger).info(eq("Decision: %s"), event.capture());
    return mapper.readTree(event.getValue().toString());
  }

  @Test
  void decisionLogs_fullSignature_includesAllFields() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(false).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "charlie");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    // Log a decision with all optional fields
    // startTime is in milliseconds
    long startTime = System.currentTimeMillis();
    decisionLogger.logDecision(
        "decision-789",
        input,
        result,
        "data.authz.allow",
        "user@example.com", // requested_by
        startTime, // startTime in milliseconds
        null, // metrics
        null // ndCacheValues
        );

    // Verify no errors occurred
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void decisionLogs_publicMethod_delegatesToInnerClass() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(false).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    // Create test input and result
    JsonNode input = mapper.createObjectNode().put("user", "dave");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    // Log a decision using public method (as called from Opa.java)
    long startTime = System.currentTimeMillis();
    plugin.logDecision("decision-999", input, result, "data.authz.allow", startTime, null, null);

    // Verify no errors occurred
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void decisionLogs_includesEveryMetricType() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(true).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    DecisionLogPlugin.DecisionLogs decisionLogger = plugin.getDecisionLogs();

    SimpleMetrics metrics = new SimpleMetrics();
    metrics.timer("request").start();
    metrics.timer("request").stop();
    metrics.counter("request").add(3);
    metrics.histogram("request").update(11);

    JsonNode input = mapper.createObjectNode().put("user", "erin");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    decisionLogger.logDecision(
        "decision-metrics", input, result, "data.authz.allow", null, 0, metrics, null);

    // Counters and histograms have no Jackson-visible property, so default serialization throws
    // and logDecision swallows it — dropping the whole event, not just the metric.
    verify(mockLogger, never()).error(anyString(), any());

    ArgumentCaptor<String> logged = ArgumentCaptor.forClass(String.class);
    verify(mockLogger, atLeastOnce()).info(eq("Decision: %s"), logged.capture());
    JsonNode event = assertDoesNotThrow(() -> mapper.readTree(logged.getValue()));
    JsonNode metricsNode = event.get("metrics");

    // Key naming follows Go's metrics.formatKey: timer_<name>_ns, counter_<name>, histogram_<name>.
    assertTrue(metricsNode.has("timer_request_ns"), metricsNode.toString());
    assertEquals(3, metricsNode.get("counter_request").asInt());
    assertEquals(1, metricsNode.get("histogram_request").get("count").asInt());
    assertEquals(11, metricsNode.get("histogram_request").get("99%").asInt());
  }

  /** A Metric that is none of the three known types, but is serializable by Jackson. */
  private static final class CustomMetric implements Metrics.Metric {
    public int getValue() {
      return 7;
    }
  }

  @Test
  void decisionLogs_unknownMetricType_fallsBackToItsBareName() {
    Config.DecisionLogsConfig decisionLogs =
        new Config.DecisionLogsConfig().setConsole(true).setService("test-service");
    config.setDecisionLogs(decisionLogs);

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin = (DecisionLogPlugin) plugin.initialize(manager);
    plugin.start();

    // Metrics is a public interface, so an implementation can report metrics that are none of
    // Timer/Counter/Histogram. Go's formatKey keeps those under the bare name; so do we.
    Metrics metrics = mock(Metrics.class);
    when(metrics.all()).thenReturn(Collections.singletonMap("custom", new CustomMetric()));

    JsonNode input = mapper.createObjectNode().put("user", "frank");
    JsonNode result = mapper.createObjectNode().put("allow", true);

    plugin
        .getDecisionLogs()
        .logDecision("decision-custom", input, result, "data.authz.allow", null, 0, metrics, null);

    verify(mockLogger, never()).error(anyString(), any());

    ArgumentCaptor<String> logged = ArgumentCaptor.forClass(String.class);
    verify(mockLogger, atLeastOnce()).info(eq("Decision: %s"), logged.capture());
    JsonNode event = assertDoesNotThrow(() -> mapper.readTree(logged.getValue()));

    assertEquals(7, event.get("metrics").get("custom").get("value").asInt());
  }
}
