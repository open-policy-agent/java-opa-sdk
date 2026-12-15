package io.github.open_policy_agent.opa.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.metrics.Metrics.Counter;
import io.github.open_policy_agent.opa.metrics.Metrics.Histogram;
import io.github.open_policy_agent.opa.metrics.Metrics.Metric;
import io.github.open_policy_agent.opa.metrics.Metrics.Timer;
import java.time.Duration;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;

class SimpleMetricsTest {

  @Test
  void counter_isRegisteredOnceAndAccumulates() {
    SimpleMetrics metrics = new SimpleMetrics();

    Counter counter = metrics.counter("hits");
    assertNotNull(counter, "counter(String) must not return null");
    assertSame(counter, metrics.counter("hits"), "repeated lookups must return the same counter");

    assertEquals(0, counter.value());
    counter.incr();
    counter.add(41);
    assertEquals(42, counter.value());
  }

  @Test
  void timer_addsUpEveryInterval() throws InterruptedException {
    Timer timer = new SimpleMetrics().timer("eval");

    timer.start();
    Thread.sleep(20);
    timer.stop();
    timer.start();
    timer.stop();

    // The first interval alone is at least 20ms; keeping only the last one would report far less.
    assertTrue(timer.value().compareTo(Duration.ofMillis(20)) >= 0, timer.value().toString());
  }

  @Test
  void timer_stopWithoutStart_doesNothing() throws InterruptedException {
    Timer timer = new SimpleMetrics().timer("eval");

    timer.stop();
    assertEquals(Duration.ZERO, timer.value());

    timer.start();
    timer.stop();
    Duration total = timer.value();
    Thread.sleep(20);
    timer.stop();
    assertEquals(total, timer.value(), "a second stop() must not add time");
  }

  @Test
  void timer_valueWhileRunning_returnsTotalSoFar() {
    Timer timer = new SimpleMetrics().timer("eval");
    timer.start();
    timer.stop();
    Duration total = timer.value();

    timer.start();

    assertEquals(total, timer.value(), "the running interval must not count until stop()");
  }

  @Test
  void timer_sharedAcrossThreads_neverReportsNegativeDuration() throws InterruptedException {
    SimpleMetrics metrics = new SimpleMetrics();
    int numThreads = 8;
    int iterations = 500;
    Timer[] timers = new Timer[numThreads];
    Queue<Duration> negatives = new ConcurrentLinkedQueue<>();

    Thread[] threads = new Thread[numThreads];
    for (int i = 0; i < numThreads; i++) {
      final int threadId = i;
      threads[i] =
          new Thread(
              () -> {
                for (int j = 0; j < iterations; j++) {
                  Timer timer = metrics.timer("shared");
                  timer.start();
                  timer.stop();
                  Duration value = timer.value();
                  if (value.isNegative()) {
                    negatives.add(value);
                  }
                  timers[threadId] = timer;
                }
              });
    }
    for (Thread thread : threads) {
      thread.start();
    }
    for (Thread thread : threads) {
      thread.join();
    }

    // Assert here rather than in the threads, where a failed assertion would not fail the test.
    assertTrue(negatives.isEmpty(), "timer reported a negative duration: " + negatives);
    for (Timer timer : timers) {
      assertSame(timers[0], timer, "every thread must get the same timer");
    }
  }

  @Test
  void histogram_isRegisteredOnce() {
    SimpleMetrics metrics = new SimpleMetrics();

    Histogram histogram = metrics.histogram("sizes");
    assertNotNull(histogram, "histogram(String) must not return null");
    assertSame(
        histogram, metrics.histogram("sizes"), "repeated lookups must return the same histogram");
  }

  @Test
  void histogram_withoutUpdates_reportsZeros() {
    Histogram.Values values = new SimpleMetrics().histogram("sizes").value();

    assertEquals(0, values.count);
    assertEquals(0, values.min);
    assertEquals(0, values.max);
    assertEquals(0, values.mean);
    assertEquals(0, values.stddev);
    assertEquals(0, values.median);
    assertNotNull(values.percentiles);
  }

  @Test
  void histogram_reportsStatsMatchingGoMetrics() {
    SimpleMetrics metrics = new SimpleMetrics();
    Histogram histogram = metrics.histogram("sizes");
    for (int i = 1; i <= 9; i++) {
      histogram.update(i);
    }

    Histogram.Values values = histogram.value();

    assertEquals(9, values.count);
    assertEquals(1, values.min);
    assertEquals(9, values.max);
    assertEquals(5, values.mean);
    // Population stddev of 1..9 is sqrt(60/9) = 2.58, rounded to 3.
    assertEquals(3, values.stddev);
    assertEquals(5, values.median);
    // go-metrics interpolates: the 75th percentile sits at position 0.75 * (9 + 1) = 7.5,
    // i.e. halfway between the 7th and 8th samples.
    assertEquals(8, values.percentiles.get("75%"));
    // Positions at or past the sample count clamp to the largest sample.
    assertEquals(9, values.percentiles.get("90%"));
    assertEquals(9, values.percentiles.get("95%"));
    assertEquals(9, values.percentiles.get("99%"));
    assertEquals(9, values.percentiles.get("99.9%"));
    assertEquals(9, values.percentiles.get("99.99%"));
  }

  @Test
  void histogram_beyondReservoirCapacity_keepsCountingUpdates() {
    Histogram histogram = new SimpleMetrics().histogram("sizes");
    for (int i = 0; i < 5000; i++) {
      histogram.update(7);
    }

    Histogram.Values values = histogram.value();

    assertEquals(5000, values.count);
    assertEquals(7, values.min);
    assertEquals(7, values.max);
    assertEquals(7, values.median);
  }

  @Test
  void all_containsEveryRegisteredMetricType() {
    SimpleMetrics metrics = new SimpleMetrics();
    metrics.timer("request");
    metrics.counter("request");
    metrics.histogram("request");

    Map<String, Metric> all = metrics.all();

    assertEquals(3, all.size(), "metric types with the same name must not overwrite each other");
    assertTrue(all.get("timer_request_ns") instanceof Timer, "timer missing from all()");
    assertTrue(all.get("counter_request") instanceof Counter, "counter missing from all()");
    assertTrue(all.get("histogram_request") instanceof Histogram, "histogram missing from all()");
  }

  @Test
  void clear_removesEveryMetricType() {
    SimpleMetrics metrics = new SimpleMetrics();
    metrics.timer("rego_query_eval");
    metrics.counter("hits");
    metrics.histogram("sizes");

    metrics.clear();

    assertTrue(metrics.all().isEmpty(), "clear() must drop timers, counters and histograms");
  }

  @Test
  void printer_rendersCounterAndHistogramRows() {
    SimpleMetrics metrics = new SimpleMetrics();
    metrics.counter("hits").add(3);
    metrics.histogram("sizes").update(11);

    String table = MetricsPrinter.metricsToString(metrics);

    assertTrue(table.contains("counter_hits"), table);
    assertTrue(table.contains("histogram_sizes_count"), table);
    assertTrue(table.contains("histogram_sizes_99.99%"), table);
  }

  @Test
  void histogram_saturatesStatsAboveIntRange() {
    // Go feeds histograms nanosecond timings, and Integer.MAX_VALUE nanoseconds is only 2.147s.
    // Values' fields are int, so saturate the way count already does rather than wrap negative.
    Histogram histogram = new SimpleMetrics().histogram("eval_ns");
    histogram.update(3e9);

    Histogram.Values values = histogram.value();

    assertEquals(Integer.MAX_VALUE, values.min);
    assertEquals(Integer.MAX_VALUE, values.max);
    assertEquals(Integer.MAX_VALUE, values.mean);
    assertEquals(Integer.MAX_VALUE, values.median);
    assertEquals(Integer.MAX_VALUE, values.percentiles.get("99%"));
  }

  @Test
  void histogram_saturatesStatsBelowIntRange() {
    Histogram histogram = new SimpleMetrics().histogram("drift");
    histogram.update(-3e9);

    Histogram.Values values = histogram.value();

    assertEquals(Integer.MIN_VALUE, values.min);
    assertEquals(Integer.MIN_VALUE, values.max);
  }
}
