package io.github.open_policy_agent.opa.plugins;

import io.github.open_policy_agent.opa.bundle.Bundle;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.metrics.Metrics;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.rego.Engine;
import io.github.open_policy_agent.opa.storage.Store;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Plugin that logs policy decision events.
 *
 * <p>DecisionLogPlugin records policy decisions for audit, compliance, and analytics purposes. It:
 *
 * <ul>
 *   <li>Buffers decision events in memory
 *   <li>Periodically uploads batches to a configured service
 *   <li>Optionally logs decisions to console
 *   <li>Supports masking and dropping sensitive decisions
 * </ul>
 */
public final class DecisionLogPlugin implements Plugin {

  private static final long DEFAULT_UPLOAD_SIZE_LIMIT_BYTES = 32768;
  private static final long RETRY_BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(1);

  private DecisionLogs decisionLogs;
  private int resolvedMinDelaySeconds = Config.DecisionLogsConfig.DEFAULT_MIN_DELAY_SECONDS;
  private int resolvedMaxDelaySeconds = Config.DecisionLogsConfig.DEFAULT_MAX_DELAY_SECONDS;
  private PluginManager manager;
  private ScheduledExecutorService scheduler;
  private PluginManager.BundleActivationListener policyListener;

  public DecisionLogPlugin() {}

  @Override
  @SuppressWarnings("deprecation") // the top-level delays stay supported as a fallback
  public Set<String> validate(PluginManager manager) {
    Set<String> errors = new HashSet<>();

    Config.DecisionLogsConfig logsConfig = manager.getConfig().getDecisionLogs();
    if (logsConfig == null) {
      return errors; // No decision logs config is valid
    }

    // If service is specified, validate it exists
    if (logsConfig.getService() != null && !logsConfig.getService().isEmpty()) {
      if (manager.getConfig().getService(logsConfig.getService()) == null) {
        errors.add(
            "Decision logs references non-existent service '" + logsConfig.getService() + "'");
      }
    }

    // Validate delay settings using the same defaults as start() (OPA Go rejects when
    // post-default min > max; e.g. max_delay_seconds: 120 alone defaults min to 300).
    Integer configuredMin = logsConfig.getMinDelaySeconds();
    Integer configuredMax = logsConfig.getMaxDelaySeconds();
    if (configuredMin != null && configuredMin < 0) {
      errors.add("Decision logs min_delay_seconds must be >= 0");
    }
    if (configuredMax != null && configuredMax < 0) {
      errors.add("Decision logs max_delay_seconds must be >= 0");
    }
    int effectiveMin =
        configuredMin != null ? configuredMin : Config.DecisionLogsConfig.DEFAULT_MIN_DELAY_SECONDS;
    int effectiveMax =
        configuredMax != null ? configuredMax : effectiveMin * 2;
    if (effectiveMin > effectiveMax) {
      errors.add(
          "Decision logs min_delay_seconds ("
              + effectiveMin
              + ") cannot be greater than max_delay_seconds ("
              + effectiveMax
              + ")");
    }

    // Validate reporting config if present: OPA requires both delays or neither
    if (logsConfig.getReporting() != null) {
      Config.ReportingConfig reporting = logsConfig.getReporting();
      Integer rMin = reporting.getMinDelaySeconds();
      Integer rMax = reporting.getMaxDelaySeconds();
      if (rMin != null && rMin < 0) {
        errors.add("Decision logs reporting min_delay_seconds must be >= 0");
      }
      if (rMax != null && rMax < 0) {
        errors.add("Decision logs reporting max_delay_seconds must be >= 0");
      }
      final Integer eventLimit = reporting.getBufferSizeLimitEvents();
      if (eventLimit != null && eventLimit < 1) {
        errors.add("Decision logs reporting buffer_size_limit_events must be higher than 0");
      }
      if (rMin != null && rMax == null) {
        errors.add("Decision logs reporting is missing 'max_delay_seconds'");
      } else if (rMin == null && rMax != null) {
        errors.add("Decision logs reporting is missing 'min_delay_seconds'");
      } else if (rMin != null && rMin > rMax) {
        errors.add(
            "Decision logs reporting min_delay_seconds ("
                + rMin
                + ") cannot be greater than max_delay_seconds ("
                + rMax
                + ")");
      }
    }

    return errors;
  }

  @Override
  public Plugin initialize(PluginManager manager) {
    DecisionLogPlugin plugin = new DecisionLogPlugin();
    plugin.manager = manager;
    plugin.scheduler = BundleDownloader.newPollScheduler("opa-decision-log-scheduler");

    Config.DecisionLogsConfig logsConfig = manager.getConfig().getDecisionLogs();
    if (logsConfig != null) {
      plugin.decisionLogs =
          new DecisionLogs(manager.getLogger(), manager)
              .setConsole(logsConfig.getConsole())
              .setService(logsConfig.getService())
              .setMaskDecision(logsConfig.getMaskDecision())
              .setDropDecision(logsConfig.getDropDecision())
              .setResource(logsConfig.getResource())
              .setReporting(logsConfig.getReporting());

      plugin.decisionLogs.setFlushExecutor(plugin.scheduler);

      final int[] delays = logsConfig.flushDelaysSeconds();
      plugin.resolvedMinDelaySeconds = delays[0];
      plugin.resolvedMaxDelaySeconds = delays[1];

      // A new bundle means a new policy, so the cached mask and drop queries have to be rebuilt.
      DecisionLogs logs = plugin.decisionLogs;
      plugin.policyListener = bundleName -> logs.invalidatePolicyQueries();
      manager.registerBundleActivationListener(plugin.policyListener);
    }

    return plugin;
  }

  @Override
  public void start() {
    if (decisionLogs == null) {
      manager.updatePluginStatus("decision_logs", PluginManager.Status.OK);
      return;
    }

    scheduleNextFlush(0);

    manager.updatePluginStatus("decision_logs", PluginManager.Status.OK);
  }

  int resolvedMinDelaySeconds() {
    return resolvedMinDelaySeconds;
  }

  int resolvedMaxDelaySeconds() {
    return resolvedMaxDelaySeconds;
  }

  /** Seconds before retry number {@code failures} + 1: 1s doubling, capped at the max delay. */
  static int retryDelaySeconds(int failures, int maxDelaySeconds) {
    return (int) Math.min(1L << Math.min(failures, 30), maxDelaySeconds);
  }

  // After a successful flush the next one comes after a uniformly random delay in [min, max],
  // matching Go-OPA's jittered reporting interval; after a failed one it is a backoff retry
  // (mirrors BundleDownloader.scheduleNextPoll). The task chains itself because
  // ScheduledExecutorService has no jitter. RejectedExecutionException after a shutdown ends it.
  private void scheduleNextFlush(int failures) {
    final long delay =
        failures > 0
            ? retryDelaySeconds(failures - 1, resolvedMaxDelaySeconds)
            : resolvedMinDelaySeconds >= resolvedMaxDelaySeconds
                ? resolvedMinDelaySeconds
                : ThreadLocalRandom.current()
                    .nextLong(resolvedMinDelaySeconds, (long) resolvedMaxDelaySeconds + 1);
    try {
      scheduler.schedule(
          () -> {
            int nextFailures = failures + 1;
            try {
              if (decisionLogs.flush()) {
                nextFailures = 0;
              }
            } catch (Exception e) {
              // flush() handles its own logging; swallow so the chain keeps flushing. Only
              // Exception is caught here: Errors (OOM, etc.) propagate and let the executor's
              // uncaught-exception handler tear down the pool.
            } finally {
              scheduleNextFlush(nextFailures);
            }
          },
          delay,
          TimeUnit.SECONDS);
    } catch (RejectedExecutionException stopped) {
      // Scheduler was shut down; let the chain end.
    }
  }

  @Override
  public void stop() {
    if (policyListener != null) {
      manager.deregisterBundleActivationListener(policyListener);
      policyListener = null;
    }

    if (scheduler != null) {
      manager.getLogger().info("Stopping decision logs plugin...");

      // Flush any remaining logs before shutting down
      if (decisionLogs != null) {
        decisionLogs.flush();
        if (decisionLogs.pending() > 0) {
          manager
              .getLogger()
              .warn("Shutting down with %d undelivered decision log events", decisionLogs.pending());
        }
      }

      scheduler.shutdown();
      try {
        if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
          manager
              .getLogger()
              .warn("Decision logs plugin scheduler did not terminate, forcing shutdown");
          scheduler.shutdownNow();
        }
      } catch (InterruptedException e) {
        manager.getLogger().warn("Interrupted while stopping decision logs plugin");
        scheduler.shutdownNow();
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * Log a decision event. This is the main entry point for logging decisions.
   *
   * @param decisionId unique identifier for this decision
   * @param input the input document
   * @param result the policy decision result
   * @param path the policy path evaluated
   * @param startTime startTime when the decision was made (Instant)
   * @param metrics performance metrics for the decision (optional)
   * @param ndCacheValues non-deterministic cache values used during evaluation (optional)
   */
  public void logDecision(
      String decisionId,
      JsonNode input,
      JsonNode result,
      String path,
      long startTime,
      Metrics metrics,
      Map<String, java.util.List<io.github.open_policy_agent.opa.rego.EvaluationContext.CacheCall>>
          ndCacheValues) {
    if (decisionLogs != null) {
      decisionLogs.logDecision(
          decisionId, input, result, path, null, startTime, metrics, ndCacheValues);
    }
  }

  /**
   * Get the DecisionLogs instance for testing.
   *
   * @return the DecisionLogs instance, or null if not configured
   */
  public DecisionLogs getDecisionLogs() {
    return decisionLogs;
  }

  public void flush() {
    decisionLogs.flush();
  }

  /** Decision logger that buffers and uploads decision events. */
  public static class DecisionLogs {
    // Jackson 3 has java.time support built-in; no need to register JavaTimeModule.
    private static final ObjectMapper MAPPER = JsonMapper.shared();

    private final Logger logger;
    private final PluginManager manager;
    private final ConcurrentLinkedDeque<ObjectNode> buffer = new ConcurrentLinkedDeque<>();
    // ConcurrentLinkedDeque.size() walks the list, which is too slow to call per decision.
    private final AtomicInteger buffered = new AtomicInteger();
    private final AtomicBoolean dropWarned = new AtomicBoolean();
    private volatile long retryNotBeforeNanos = System.nanoTime();
    // The buffer limit starts its flush here instead of on the logging thread, which would
    // otherwise wait for the upload.
    private final AtomicBoolean flushQueued = new AtomicBoolean();
    private Executor flushExecutor = Runnable::run;
    private Boolean console;
    private String service;
    private Integer minDelaySeconds;
    private Integer maxDelaySeconds;
    private String resource;
    private Config.ReportingConfig reporting;
    private GzipChunkEncoder encoder = new GzipChunkEncoder(DEFAULT_UPLOAD_SIZE_LIMIT_BYTES);
    private final PolicyQuery maskPolicy =
        new PolicyQuery("mask", "masking", "mask_decision", Config.DecisionLogsConfig.DEFAULT_MASK_DECISION);
    private final PolicyQuery dropPolicy =
        new PolicyQuery("drop", "dropping", "drop_decision", Config.DecisionLogsConfig.DEFAULT_DROP_DECISION);

    private DecisionLogs(Logger logger, PluginManager manager) {
      this.logger = logger;
      this.manager = manager;
    }

    public DecisionLogs setConsole(Boolean console) {
      this.console = console;
      return this;
    }

    public String getService() {
      return service;
    }

    public DecisionLogs setService(String service) {
      this.service = service;
      return this;
    }

    public DecisionLogs setMaskDecision(String maskDecision) {
      maskPolicy.setPath(maskDecision);
      return this;
    }

    public DecisionLogs setDropDecision(String dropDecision) {
      dropPolicy.setPath(dropDecision);
      return this;
    }

    /** @deprecated the flush schedule is resolved from {@code reporting}; this is no longer used. */
    @Deprecated
    public Integer getMinDelaySeconds() {
      return minDelaySeconds;
    }

    /** @deprecated the flush schedule is resolved from {@code reporting}; this is no longer used. */
    @Deprecated
    public DecisionLogs setMinDelaySeconds(Integer minDelaySeconds) {
      this.minDelaySeconds = minDelaySeconds;
      return this;
    }

    /** @deprecated the flush schedule is resolved from {@code reporting}; this is no longer used. */
    @Deprecated
    public Integer getMaxDelaySeconds() {
      return maxDelaySeconds;
    }

    /** @deprecated the flush schedule is resolved from {@code reporting}; this is no longer used. */
    @Deprecated
    public DecisionLogs setMaxDelaySeconds(Integer maxDelaySeconds) {
      this.maxDelaySeconds = maxDelaySeconds;
      return this;
    }

    public String getResource() {
      return resource;
    }

    public DecisionLogs setResource(String resource) {
      this.resource = resource;
      return this;
    }

    public DecisionLogs setReporting(Config.ReportingConfig reporting) {
      this.reporting = reporting;
      this.encoder = new GzipChunkEncoder(uploadSizeLimit(reporting));
      return this;
    }

    /** {@code upload_size_limit_bytes}, brought into the range OPA accepts with OPA's warning. */
    private long uploadSizeLimit(Config.ReportingConfig reporting) {
      final Long configured = reporting != null ? reporting.getUploadSizeLimitBytes() : null;
      if (configured == null) {
        return DEFAULT_UPLOAD_SIZE_LIMIT_BYTES;
      }
      if (configured > GzipChunkEncoder.MAX_LIMIT) {
        logger.warn(
            "the configured `upload_size_limit_bytes` (%d) has been set to the maximum limit (%d)",
            configured, GzipChunkEncoder.MAX_LIMIT);
        return GzipChunkEncoder.MAX_LIMIT;
      }
      if (configured < GzipChunkEncoder.MIN_LIMIT) {
        logger.warn(
            "the configured `upload_size_limit_bytes` (%d) has been set to the minimum limit (%d)",
            configured, GzipChunkEncoder.MIN_LIMIT);
        return GzipChunkEncoder.MIN_LIMIT;
      }
      return configured;
    }

    /**
     * Log a decision event with full OPA-compatible fields.
     *
     * @param decisionId unique identifier for this decision
     * @param input the input document
     * @param result the policy decision result
     * @param path the policy path evaluated
     * @param requestedBy identity of the client that requested the decision (optional)
     * @param startTime timestamp when the decision was made (milliseconds since epoch, 0 = use
     *     current time)
     * @param metrics performance metrics for the decision (optional)
     * @param ndCacheValues non-deterministic cache values used during evaluation (optional)
     */
    public void logDecision(
        String decisionId,
        JsonNode input,
        JsonNode result,
        String path,
        String requestedBy,
        long startTime,
        Metrics metrics,
        Map<String, java.util.List<io.github.open_policy_agent.opa.rego.EvaluationContext.CacheCall>>
            ndCacheValues) {
      try {
        // Convert startTime (milliseconds since epoch) to Instant
        java.time.Instant timestamp = null;
        if (startTime > 0) {
          timestamp = java.time.Instant.ofEpochMilli(startTime);
        }
        ObjectNode event =
            buildDecisionEvent(
                decisionId, input, result, path, requestedBy, timestamp, metrics, ndCacheValues);

        // As in OPA, the drop policy sees the event before the mask policy changes it.
        if (shouldDrop(event)) {
          return;
        }

        if (!applyMask(event)) {
          return; // masking failed: drop the event rather than log it unmasked, as OPA Go does
        }

        // Add to buffer (thread-safe)
        buffer.add(event);
        buffered.incrementAndGet();

        trimToLimit();
        if (buffered.get() >= bufferLimit() && System.nanoTime() - retryNotBeforeNanos >= 0) {
          flushInBackground();
        }

        // Log to console if enabled
        if (Boolean.TRUE.equals(console)) {
          logger.info("Decision: %s", event.toString());
        }

      } catch (Exception e) {
        logger.error("Failed to log decision: %s", e.getMessage());
      }
    }

    /**
     * Evaluate the configured {@code drop_decision} policy against the event, which is its input as
     * it is for masking. As in OPA, only a {@code true} result drops the event, and so does a policy
     * that fails to evaluate, since the event may be one it would have dropped.
     *
     * @param event the decision event, before masking
     * @return true when the event must not be logged
     */
    private boolean shouldDrop(ObjectNode event) {
      try {
        Engine.PreparedQuery query = dropPolicy.query();
        if (query == null) {
          return false; // no drop_decision configured, or no drop policy in the bundle
        }

        // The typed overload strips the {"result": <value>} envelope IR plans add.
        List<Object> results = query.eval(MAPPER.convertValue(event, Object.class), Object.class);
        // Go-OPA's ResultSet.Allowed: a single result that is the boolean true.
        if (results.size() == 1 && Boolean.TRUE.equals(results.get(0))) {
          logger.debug("Decision log event to path %s dropped", event.path("path").asString());
          return true;
        }
        return false;
      } catch (Exception e) {
        logger.error("Log drop decision failed: %s", describe(e));
        return true;
      }
    }

    /**
     * Evaluate the configured {@code mask_decision} policy against the event and apply the
     * redactions it returns. The event is the policy's input, so rules address the decision's data
     * as {@code /input/...}, {@code /result/...} or {@code /nd_builtin_cache/...}.
     *
     * @param event the decision event to redact in place
     * @return true when the event may be logged, false when masking failed and it must be dropped
     */
    private boolean applyMask(ObjectNode event) {
      try {
        Engine.PreparedQuery query = maskPolicy.query();
        if (query == null) {
          return true; // no mask_decision configured, or no mask policy in the bundle
        }

        // The typed overload strips the {"result": <value>} envelope IR plans add.
        List<Object> results = query.eval(MAPPER.convertValue(event, Object.class), Object.class);
        if (results.isEmpty()) {
          return true; // mask rule undefined for this event
        }

        MaskRuleSet.parse(MAPPER.valueToTree(results.get(0))).apply(event);
        return true;
      } catch (Exception e) {
        logger.error("Log event masking failed: %s", describe(e));
        return false;
      }
    }

    /** Discard the cached mask and drop queries so the next event re-prepares them. */
    void invalidatePolicyQueries() {
      maskPolicy.invalidate();
      dropPolicy.invalidate();
    }

    /**
     * A {@code mask_decision} or {@code drop_decision} query, prepared on first use and cached
     * until a new bundle is activated (Go-OPA's preparedQueryCache). A preparation failure is cached
     * too and re-raised per event, so a broken policy drops events instead of letting them through
     * unmasked or unfiltered.
     */
    private final class PolicyQuery {
      private final String kind;
      private final String activity;
      private final String configKey;
      private final String defaultEntrypoint;
      private final Object lock = new Object();
      private volatile String entrypoint;
      private Engine.PreparedQuery query;
      private String failure;
      private boolean prepared;

      PolicyQuery(String kind, String activity, String configKey, String defaultEntrypoint) {
        this.kind = kind;
        this.activity = activity;
        this.configKey = configKey;
        this.defaultEntrypoint = defaultEntrypoint;
      }

      void setPath(String path) {
        // Configured as a data path ("/system/log/mask"); plan entrypoints have no leading slash.
        String trimmed = path == null ? "" : path.trim().replaceAll("^/+|/+$", "");
        entrypoint = trimmed.isEmpty() ? null : trimmed;
        invalidate();
      }

      /**
       * The prepared query, or null when no path is configured or no plan holds it.
       *
       * @throws IllegalStateException when the query could not be prepared
       */
      Engine.PreparedQuery query() {
        String target = entrypoint;
        if (target == null) {
          return null;
        }
        synchronized (lock) {
          if (!prepared) {
            try {
              query = prepare(target);
            } catch (RuntimeException e) {
              failure = describe(e);
            }
            // Set only after the attempt yields a query or a cached failure: an Error leaves the
            // flag unset and propagates, rather than quietly disabling the policy.
            prepared = true;
          }
          if (failure != null) {
            throw new IllegalStateException(failure);
          }
          return query;
        }
      }

      /** Discard the cached query so the next event re-prepares it. */
      void invalidate() {
        synchronized (lock) {
          prepared = false;
          query = null;
          failure = null;
        }
      }

      private Engine.PreparedQuery prepare(String target) {
        Store store = manager.getStore();
        Policy policy = store.getIrPolicyForEntrypoint(target);
        // getIrPolicyForEntrypoint falls back to the first policy it finds, so the plan itself has
        // to be looked up to tell "no such policy" apart from "some other policy".
        if (policy == null
            || policy.getPlans() == null
            || policy.getPlans().getPlans() == null
            || policy.getPlans().getPlanByName(target) == null) {
          reportMissing(target);
          return null;
        }

        return new Engine.Builder()
            .withStore(store)
            .withEntrypoint(target)
            .build()
            .prepareForEvaluation()
            .build();
      }

      // A policy not built as a plan entrypoint is silently inactive. The default path is absent
      // in most deployments, so only an explicitly configured one is worth a warning.
      private void reportMissing(String target) {
        if (defaultEntrypoint.equals(target)) {
          logger.debug("No decision log " + kind + " policy found for entrypoint '%s'", target);
          return;
        }

        logger.warn(
            "Decision log " + activity + " is inactive: no plan for " + configKey + " entrypoint '%s'."
                + " Was the bundle built with 'opa build -t plan -e %s ...'?",
            target, target);
      }
    }

    // Not every exception carries a message, so fall back to the type name rather than "null".
    private static String describe(Throwable t) {
      return t.getMessage() != null ? t.getMessage() : t.toString();
    }

    /**
     * Build a decision event JSON object per OPA specification.
     *
     * <p>Includes:
     *
     * <ul>
     *   <li>decision_id: Unique identifier
     *   <li>path: Policy path evaluated
     *   <li>input: Input document
     *   <li>result: Policy result
     *   <li>timestamp: RFC3339 timestamp
     *   <li>labels: Instance labels (from config)
     *   <li>bundles: Bundle revisions (from store)
     *   <li>requested_by: Client identity (optional)
     *   <li>metrics: Performance metrics (optional)
     *   <li>nd_builtin_cache: Non-deterministic cache values (optional)
     * </ul>
     */
    private ObjectNode buildDecisionEvent(
        String decisionId,
        JsonNode input,
        JsonNode result,
        String path,
        String requestedBy,
        Instant timestamp,
        Metrics metrics,
        Map<String, java.util.List<io.github.open_policy_agent.opa.rego.EvaluationContext.CacheCall>>
            ndCacheValues) {
      ObjectNode event = MAPPER.createObjectNode();

      // Required fields
      event.put("decision_id", decisionId);
      event.put("path", path);
      event.set("input", input);
      event.set("result", result);

      // Timestamp (RFC3339 format)
      Instant ts = (timestamp != null) ? timestamp : Instant.now();
      event.put("timestamp", DateTimeFormatter.ISO_INSTANT.format(ts));

      // Add labels from config (if present)
      final ObjectNode labels = MAPPER.createObjectNode();
      manager.getLabels().forEach(labels::put);
      event.set("labels", labels);

      // Add bundle revisions from store (if present)
      Map<String, Bundle> bundles = manager.getStore().getBundles();
      if (bundles != null && !bundles.isEmpty()) {
        ObjectNode bundlesNode = MAPPER.createObjectNode();
        for (Map.Entry<String, Bundle> entry : bundles.entrySet()) {
          ObjectNode bundleInfo = MAPPER.createObjectNode();
          // OPA's BundleInfoV1.Revision is `omitempty`: an empty revision leaves the key out.
          final String revision = BundleStatus.revisionOf(entry.getValue());
          if (revision != null) {
            bundleInfo.put("revision", revision);
          }
          bundlesNode.set(entry.getKey(), bundleInfo);
        }
        if (!bundlesNode.isEmpty()) {
          event.set("bundles", bundlesNode);
        }
      }

      // Add requested_by (optional)
      if (requestedBy != null && !requestedBy.isEmpty()) {
        event.put("requested_by", requestedBy);
      }

      // Add metrics (optional)
      if (metrics != null) {
        ObjectNode metricsNode = MAPPER.createObjectNode();

        metrics.all().forEach((key, value) -> addMetric(metricsNode, key, value));
        event.set("metrics", metricsNode);
      }

      // Add nd_builtin_cache (optional)
      if (ndCacheValues != null && !ndCacheValues.isEmpty()) {
        ObjectNode cacheNode = MAPPER.createObjectNode();

        for (Map.Entry<
                String, java.util.List<io.github.open_policy_agent.opa.rego.EvaluationContext.CacheCall>>
            entry : ndCacheValues.entrySet()) {
          ArrayNode callsArray = MAPPER.createArrayNode();

          for (io.github.open_policy_agent.opa.rego.EvaluationContext.CacheCall call : entry.getValue()) {
            ObjectNode callNode = MAPPER.createObjectNode();

            // Serialize args array
            ArrayNode argsArray = MAPPER.createArrayNode();
            for (io.github.open_policy_agent.opa.ast.types.RegoValue arg : call.getArgs()) {
              argsArray.add(MAPPER.valueToTree(arg));
            }
            callNode.set("args", argsArray);

            // Serialize result
            callNode.set("result", MAPPER.valueToTree(call.getResult()));

            callsArray.add(callNode);
          }

          cacheNode.set(entry.getKey(), callsArray);
        }

        event.set("nd_builtin_cache", cacheNode);
      }

      return event;
    }

    /**
     * Add one metric to the event's {@code metrics} object. {@link Metrics#all()} supplies the
     * type-prefixed name OPA Go publishes (see {@code metrics.formatKey}): {@code timer_<name>_ns},
     * {@code counter_<name>} or {@code histogram_<name>}.
     *
     * <p>The three known types are written out field by field rather than handed to Jackson:
     * none of them exposes a Jackson-visible property, so default serialization throws and
     * {@code logDecision} drops the whole decision event rather than one metric. Any other
     * implementation still falls back to Jackson under its bare name, as Go's default branch does.
     */
    private static void addMetric(ObjectNode metricsNode, String key, Metrics.Metric metric) {
      if (metric instanceof Metrics.Timer) {
        metricsNode.put(key, ((Metrics.Timer) metric).value().toNanos());
      } else if (metric instanceof Metrics.Counter) {
        metricsNode.put(key, ((Metrics.Counter) metric).value());
      } else if (metric instanceof Metrics.Histogram) {
        Metrics.Histogram.Values values = ((Metrics.Histogram) metric).value();
        if (values == null) {
          return;
        }
        ObjectNode stats = metricsNode.putObject(key);
        stats.put("count", values.count);
        stats.put("min", values.min);
        stats.put("max", values.max);
        stats.put("mean", values.mean);
        stats.put("stddev", values.stddev);
        stats.put("median", values.median);
        if (values.percentiles != null) {
          values.percentiles.forEach(stats::put);
        }
      } else {
        metricsNode.set(key, MAPPER.valueToTree(metric));
      }
    }

    /**
     * Flush buffered decisions to service. Only an accepted upload empties the buffer: a batch the
     * service did not accept goes back to the front of the buffer for the next flush.
     */
    protected synchronized boolean flush() {
      if (buffer.isEmpty()) {
        return true;
      }

      final List<ObjectNode> batch = new ArrayList<>();
      ObjectNode event;
      while ((event = buffer.pollFirst()) != null) {
        batch.add(event);
      }
      buffered.addAndGet(-batch.size());

      int delivered = 0;
      try {
        delivered = service != null && !service.isEmpty() ? upload(batch) : batch.size();
      } catch (RuntimeException e) {
        logger.error("Failed to flush decision logs: %s", describe(e));
      }

      if (delivered < batch.size()) {
        final List<ObjectNode> undelivered = batch.subList(delivered, batch.size());
        for (int i = undelivered.size() - 1; i >= 0; i--) {
          buffer.addFirst(undelivered.get(i));
        }
        buffered.addAndGet(undelivered.size());
        trimToLimit();
        return false;
      }

      dropWarned.set(false);
      logger.debug("Flushed %d decision log events", batch.size());
      return true;
    }

    void setFlushExecutor(Executor flushExecutor) {
      this.flushExecutor = flushExecutor;
    }

    private void flushInBackground() {
      if (!flushQueued.compareAndSet(false, true)) {
        return;
      }
      try {
        flushExecutor.execute(
            () -> {
              flushQueued.set(false);
              flush();
            });
      } catch (RejectedExecutionException stopped) {
        flushQueued.set(false);
      }
    }

    int pending() {
      return buffered.get();
    }

    private int bufferLimit() {
      return reporting != null && reporting.getBufferSizeLimitEvents() != null
          ? reporting.getBufferSizeLimitEvents()
          : 10000;
    }

    /** Drops the oldest events beyond {@code buffer_size_limit_events}. */
    private void trimToLimit() {
      final int limit = bufferLimit();
      int dropped = 0;
      while (buffered.get() > limit && buffer.pollFirst() != null) {
        buffered.decrementAndGet();
        dropped++;
      }
      if (dropped > 0) {
        // Warn once per overflow; a service that stays down would otherwise log per decision.
        final String message =
            "Dropped %d oldest decision log events: buffer_size_limit_events (%d) reached";
        if (dropWarned.compareAndSet(false, true)) {
          logger.warn(message, dropped, limit);
        } else {
          logger.debug(message, dropped, limit);
        }
      }
    }

    /**
     * Uploads the batch in gzip-compressed chunks of at most {@code upload_size_limit_bytes} and
     * waits for each answer. Returns how many events from the start of the batch were delivered;
     * the rest are to be kept for another try after a transport failure or a response that is not
     * 2xx. A missing service cannot be fixed by retrying, so that is logged and the whole batch
     * counts as done, as does an event too large to upload at all, which is dropped.
     */
    private int upload(List<ObjectNode> batch) {
      final Plugin plugin = manager.getPlugin("services");
      if (!(plugin instanceof ServicePlugin)) {
        logger.error("ServicePlugin not found or not initialized");
        return batch.size();
      }

      final ServicePlugin.Service svc = ((ServicePlugin) plugin).getService(service);
      if (svc == null) {
        logger.error("Service '%s' not found for decision logs", service);
        return batch.size();
      }

      final String path = (resource != null && !resource.isEmpty()) ? resource : "/logs";
      final List<byte[]> json = new ArrayList<>(batch.size());
      for (ObjectNode event : batch) {
        json.add(MAPPER.writeValueAsBytes(event));
      }
      int sent = 0;
      while (sent < json.size()) {
        final GzipChunkEncoder.Chunk chunk = encoder.next(json, sent);
        if (chunk == null) {
          if (!fitsWithoutNdCache(batch.get(sent), json, sent)) {
            sent++; // dropped
          }
          continue;
        }
        try {
          final int code = svc.postGzipSync(path, chunk.body());
          if (code / 100 != 2) {
            uploadFailed(json.size() - sent, "status " + code);
            return sent;
          }
        } catch (IOException | RuntimeException e) {
          uploadFailed(json.size() - sent, String.valueOf(e.getMessage()));
          return sent;
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          uploadFailed(json.size() - sent, "interrupted");
          return sent;
        }
        logger.debug("Sent %d decision logs to service '%s'", chunk.end() - sent, service);
        sent = chunk.end();
      }
      return sent;
    }

    /**
     * Handles an event that exceeds {@code upload_size_limit_bytes} on its own, as OPA's chunk
     * encoder does: its {@code nd_builtin_cache} is removed, and if it is still too large, or has no
     * cache to remove, the event is dropped.
     *
     * @return true when the event now fits and is to be encoded again, false when it is dropped
     */
    private boolean fitsWithoutNdCache(ObjectNode event, List<byte[]> json, int index) {
      if (event.remove("nd_builtin_cache") == null) {
        logger.error(
            "Log encoding failed: received a decision event size (%d) that exceeded the"
                + " upload_size_limit_bytes (%d). No ND cache to drop.",
            json.get(index).length, encoder.limit());
        return false;
      }

      json.set(index, MAPPER.writeValueAsBytes(event));
      if (GzipChunkEncoder.gzip(json, index, index + 1).length > encoder.limit()) {
        logger.error(
            "Log encoding failed: received a decision event size (%d) that exceeded the"
                + " upload_size_limit_bytes (%d) even after dropping the ND cache.",
            json.get(index).length, encoder.limit());
        return false;
      }
      logger.error(
          "ND builtins cache dropped from this event to fit under maximum upload size limits."
              + " Increase upload size limit or change usage of non-deterministic builtins.");
      return true;
    }

    private void uploadFailed(int events, String reason) {
      retryNotBeforeNanos = System.nanoTime() + RETRY_BACKOFF_NANOS;
      logger.warn(
          "Failed to upload %d decision log events to service '%s': %s; they stay buffered",
          events, service, reason);
    }
  }
}
