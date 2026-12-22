package io.github.open_policy_agent.opa.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.logging.Logger;
import io.github.open_policy_agent.opa.storage.InMem;

/**
 * Tests that an {@link Error} thrown while handling a download fails the attempt like any other
 * failure.
 *
 * <p>The catch blocks around reading and activating a bundle only see {@link Exception}s. An Error
 * that got past them, such as the {@link ExceptionInInitializerError} a static initializer throws
 * when it cannot find an SPI provider, used to be dropped: on the HTTP path into a future nobody
 * read, on the file path out of the poll task, which ended polling. The initial-activation future
 * never completed, so a caller waiting on it hung, and nothing was logged.
 */
class BundleDownloaderActivationErrorTest {

  private static final String CAUSE_MESSAGE = "No PolicyReader implementation found";

  @TempDir Path tempDir;

  private HttpServer server;
  private ScheduledExecutorService scheduler;

  @AfterEach
  void tearDown() {
    if (scheduler != null) {
      scheduler.shutdownNow();
    }
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void httpDownload_activationThrowsError_failsInitialActivation() throws Exception {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext("/bundle.tar.gz", exchange -> {
      byte[] body = {1};
      exchange.getResponseHeaders().add("Content-Type", "application/gzip");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    ErrorThrowingDownloader downloader =
        downloader("http://localhost:" + server.getAddress().getPort(), "/bundle.tar.gz", 1);

    downloader.downloadBundle().get(10, TimeUnit.SECONDS);

    assertInitialActivationFailedWithError(downloader);
  }

  @Test
  void fileDownload_activationThrowsError_failsInitialActivation() throws Exception {
    Files.write(tempDir.resolve("bundle.tar.gz"), new byte[] {1});
    ErrorThrowingDownloader downloader =
        downloader(tempDir.toUri().toString(), "bundle.tar.gz", 1);

    downloader.downloadBundle().get(10, TimeUnit.SECONDS);

    assertInitialActivationFailedWithError(downloader);
  }

  @Test
  void polling_activationThrowsError_keepsPolling() throws Exception {
    Files.write(tempDir.resolve("bundle.tar.gz"), new byte[] {1});
    ErrorThrowingDownloader downloader =
        downloader(tempDir.toUri().toString(), "bundle.tar.gz", 1);
    downloader.setPolling(new Config.PollingConfig().setMinDelaySeconds(0).setMaxDelaySeconds(0));

    scheduler = BundleDownloader.newPollScheduler("activation-error-test");
    downloader.startPolling(scheduler);

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (downloader.attempts.get() < 2 && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertTrue(
        downloader.attempts.get() >= 2,
        "the poll after a failed activation should run, but only "
            + downloader.attempts.get() + " attempt(s) did");
  }

  private static void assertInitialActivationFailedWithError(BundleDownloader downloader) {
    assertTrue(
        downloader.getInitialActivation().isCompletedExceptionally(),
        "initial activation should have failed rather than been left pending");
    ExecutionException thrown =
        assertThrows(ExecutionException.class, () -> downloader.getInitialActivation().get());
    assertInstanceOf(ExceptionInInitializerError.class, thrown.getCause());
    assertEquals(CAUSE_MESSAGE, thrown.getCause().getCause().getMessage());
  }

  private static ErrorThrowingDownloader downloader(String url, String resource, int failures) {
    Config config = new Config();
    config.setServices(
        Collections.singletonMap(
            "test-service", new Config.ServiceConfig().setName("test-service").setUrl(url)));
    PluginManager manager =
        new PluginManager.Builder()
            .withId("test")
            .withStore(new InMem())
            .withConfig(config)
            .withLogger(new Logger.StandardLogger())
            .build();

    ErrorThrowingDownloader downloader = new ErrorThrowingDownloader(manager, failures);
    downloader.setService("test-service").setResource(resource);
    return downloader;
  }

  /**
   * Throws an {@link ExceptionInInitializerError} from activation on the first {@code failures}
   * attempts, as a static initializer that cannot find an SPI provider does, and succeeds after.
   */
  private static final class ErrorThrowingDownloader extends BundleDownloader {
    final AtomicInteger attempts = new AtomicInteger();
    private final int failures;

    ErrorThrowingDownloader(PluginManager manager, int failures) {
      super("authz", manager, null);
      this.failures = failures;
    }

    @Override
    protected void activateBundle(byte[] bundleData) {
      if (attempts.incrementAndGet() <= failures) {
        throw new ExceptionInInitializerError(new IllegalStateException(CAUSE_MESSAGE));
      }
    }
  }
}
