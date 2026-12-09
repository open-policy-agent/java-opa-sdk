package io.github.open_policy_agent.opa.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.Bundle;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.ir.PolicyReader;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tests for applying the configured {@code drop_decision} policy to decision log events. The drop
 * policies come from the compiled plans in {@code src/test/resources/drop}.
 */
class DecisionLogPluginDropTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final PolicyReader POLICY_READER =
      ServiceLoader.load(PolicyReader.class).findFirst().orElseThrow();
  private static final String DROPPED = "Decision log event to path %s dropped";

  private Logger mockLogger;
  private Store store;
  private Config config;
  private PluginManager manager;

  @BeforeEach
  void setUp() {
    mockLogger = mock(Logger.class);
    store = new InMem();
    config = new Config();
    config.setServices(
        Collections.singletonMap(
            "test-service",
            new Config.ServiceConfig().setName("test-service").setUrl("https://example.com")));
  }

  private void loadPlan(String bundleName, String resource) throws IOException {
    try (InputStream plan = getClass().getResourceAsStream(resource)) {
      assertNotNull(plan, "missing plan fixture " + resource);
      Bundle bundle = new Bundle.Builder().withIrPolicy(POLICY_READER.read(plan)).build();
      store.write(bundleName, bundle, new RegoObject());
    }
  }

  private void loadDropPolicies() throws IOException {
    loadPlan("drop-bundle", "/drop/plan.json");
  }

  private DecisionLogPlugin startPlugin(String dropDecision) {
    config.setDecisionLogs(
        new Config.DecisionLogsConfig()
            .setConsole(true)
            .setService("test-service")
            .setDropDecision(dropDecision));

    manager =
        new PluginManager.Builder()
            .withId("test-opa")
            .withStore(store)
            .withConfig(config)
            .withLogger(mockLogger)
            .build();

    DecisionLogPlugin plugin = (DecisionLogPlugin) new DecisionLogPlugin().initialize(manager);
    plugin.start();
    manager.registerPlugin("decision_logs", plugin);
    return plugin;
  }

  private static ObjectNode input(String user) {
    return MAPPER.createObjectNode().put("user", user);
  }

  private static void logDecision(DecisionLogPlugin plugin, String path, JsonNode input) {
    JsonNode result = MAPPER.createObjectNode().put("allow", true);
    plugin.getDecisionLogs().logDecision("decision-1", input, result, path, null, 0, null, null);
  }

  /** The console event, which is the same object that gets buffered. */
  private JsonNode loggedEvent() throws IOException {
    ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
    verify(mockLogger).info(eq("Decision: %s"), captor.capture());
    return MAPPER.readTree(captor.getValue());
  }

  /** A dropped event is neither printed nor buffered; {@code buffered} counts the kept ones. */
  private void assertDropped(DecisionLogPlugin plugin, int buffered) {
    verify(mockLogger, never()).info(eq("Decision: %s"), anyString());
    assertEquals(buffered, plugin.getDecisionLogs().pending(), "a dropped event must not be buffered");
  }

  @Test
  void logDecision_dropPolicyTrue_dropsEvent() throws IOException {
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("system/log/drop");

    logDecision(plugin, "health/live", input("alice"));

    assertDropped(plugin, 0);
    verify(mockLogger).debug(DROPPED, "health/live");
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void logDecision_dropPolicyUndefined_keepsEvent() throws IOException {
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("system/log/drop");

    logDecision(plugin, "authz/allow", input("alice"));

    assertEquals("authz/allow", loggedEvent().get("path").asString());
    verify(mockLogger, never()).debug(eq(DROPPED), any());
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void logDecision_dropPolicyFalse_keepsEventAndTrueDropsIt() throws IOException {
    // test/log/drop_default is false by default and true for bob.
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("test/log/drop_default");

    logDecision(plugin, "authz/allow", input("alice"));
    assertEquals("alice", loggedEvent().get("input").get("user").asString());

    reset(mockLogger);
    logDecision(plugin, "authz/allow", input("bob"));
    assertDropped(plugin, 1);
  }

  @Test
  void logDecision_dropPolicyNotBoolean_keepsEvent() throws IOException {
    // test/log/drop_not_boolean is a non-empty set: truthy to a reader, but not the boolean true.
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("test/log/drop_not_boolean");

    logDecision(plugin, "authz/allow", input("alice"));

    assertEquals("alice", loggedEvent().get("input").get("user").asString());
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void logDecision_dropEvaluationFails_dropsEvent() throws IOException {
    // test/log/drop_error calls regex.match, which is not on this module's classpath.
    loadPlan("drop-bundle", "/drop/plan-error.json");
    DecisionLogPlugin plugin = startPlugin("test/log/drop_error");

    // Twice: the cached preparation failure has to keep dropping events.
    logDecision(plugin, "authz/allow", input("alice"));
    logDecision(plugin, "authz/allow", input("alice"));

    verify(mockLogger, times(2)).error(eq("Log drop decision failed: %s"), contains("regex.match"));
    assertDropped(plugin, 0);
  }

  @Test
  void logDecision_dropPolicySeesTheEventBeforeMasking() throws IOException {
    // system/log/mask erases /input/password, and system/log/drop drops a password of "secret".
    loadPlan("drop-bundle", "/drop/plan-mask.json");
    DecisionLogPlugin plugin = startPlugin("system/log/drop");

    logDecision(plugin, "authz/allow", input("alice").put("password", "secret"));
    assertDropped(plugin, 0);

    reset(mockLogger);
    logDecision(plugin, "authz/allow", input("alice").put("password", "hunter2"));
    JsonNode event = loggedEvent();
    assertFalse(event.get("input").has("password"), "a kept event is still masked");
    assertEquals("[\"/input/password\"]", event.get("erased").toString());
  }

  @Test
  void logDecision_uploadedBatch_leavesOutTheDroppedEvent() throws Exception {
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("system/log/drop");

    ServicePlugin services = mock(ServicePlugin.class);
    ServicePlugin.Service service = mock(ServicePlugin.Service.class);
    when(services.getService("test-service")).thenReturn(service);
    when(service.postGzipSync(eq("/logs"), any(byte[].class))).thenReturn(200);
    manager.registerPlugin("services", services);

    logDecision(plugin, "health/live", input("alice"));
    logDecision(plugin, "authz/allow", input("alice"));
    plugin.flush();

    ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
    verify(service).postGzipSync(eq("/logs"), body.capture());
    JsonNode batch = MAPPER.readTree(GzipChunkEncoderTest.gunzip(body.getValue()));
    assertEquals(1, batch.size());
    assertEquals("authz/allow", batch.get(0).get("path").asString());
  }

  @Test
  void logDecision_noDropPolicyInBundle_keepsEventsAndWarnsOnce() throws IOException {
    // Bundles are loaded, but none of them was built with the drop entrypoint.
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("system/log/other_drop");

    logDecision(plugin, "health/live", input("alice"));
    logDecision(plugin, "health/live", input("alice"));

    verify(mockLogger, times(2)).info(eq("Decision: %s"), anyString());
    verify(mockLogger, times(1))
        .warn(
            contains("dropping is inactive"),
            eq("system/log/other_drop"),
            eq("system/log/other_drop"));
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void logDecision_noBundlesLoaded_keepsEventWithoutWarning() throws IOException {
    DecisionLogPlugin plugin = startPlugin(Config.DecisionLogsConfig.DEFAULT_DROP_DECISION);

    logDecision(plugin, "health/live", input("alice"));

    assertEquals("health/live", loggedEvent().get("path").asString());
    // The default applies to every deployment, so its absence is not worth a warning.
    verify(mockLogger, never()).warn(anyString(), any(), any());
    verify(mockLogger, never()).error(anyString(), any());
  }

  @Test
  void logDecision_bundleActivation_rebuildsDropQuery() throws IOException {
    DecisionLogPlugin plugin = startPlugin("system/log/drop");

    logDecision(plugin, "health/live", input("alice"));
    assertEquals("health/live", loggedEvent().get("path").asString());

    loadDropPolicies();
    manager.notifyBundleActivation("drop-bundle");

    reset(mockLogger);
    logDecision(plugin, "health/live", input("alice"));
    assertDropped(plugin, 1);
  }

  @Test
  void logDecision_dropDecisionWithSlashes_isAccepted() throws IOException {
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("/system/log/drop/");

    logDecision(plugin, "health/live", input("alice"));

    assertDropped(plugin, 0);
  }

  @Test
  void logDecision_dropDecisionEmpty_keepsEvent() throws IOException {
    loadDropPolicies();
    DecisionLogPlugin plugin = startPlugin("");

    logDecision(plugin, "health/live", input("alice"));

    assertEquals("health/live", loggedEvent().get("path").asString());
    verify(mockLogger, never()).warn(anyString(), any(), any());
  }
}
