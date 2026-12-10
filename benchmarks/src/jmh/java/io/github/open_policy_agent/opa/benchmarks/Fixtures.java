package io.github.open_policy_agent.opa.benchmarks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Loads benchmark fixtures (compiled policy bundles and their inputs) from the module's classpath
 * resources.
 *
 * <p>Bundles live under {@code src/jmh/resources/fixtures/<name>/} and contain the files a
 * {@link io.github.open_policy_agent.opa.bundle.FileSystemBundleLoader} reads: a compiled
 * {@code plan.json}, the {@code .rego} source it was built from, and usually a {@code data.json} and
 * {@code .manifest}. The {@code plan.json} files are produced with {@code opa build -t plan} (see
 * the module README), so runs are reproducible without an OPA toolchain on the machine running the
 * benchmarks.
 *
 * <p>Because {@code FileSystemBundleLoader} reads from a real directory rather than the classpath,
 * {@link #extractBundle(String, String...)} copies the bundle's files out to a temporary directory.
 */
public final class Fixtures {

  private Fixtures() {}

  /**
   * Copy the named bundle's files to a fresh temporary directory and return that directory. The
   * directory (and its contents) is deleted when the JVM exits.
   *
   * <p>Classpath resources cannot be listed portably (they may live inside a jar), so callers name
   * the files that make up their bundle. A missing file fails the run rather than silently
   * benchmarking a partial bundle.
   *
   * @param name the fixture bundle name (e.g. {@code "rbac"})
   * @param files the files to copy, relative to the fixture directory
   * @return the temporary directory containing the bundle files
   */
  public static Path extractBundle(String name, String... files) {
    try {
      Path dir = Files.createTempDirectory("opa-bench-" + name + "-");
      dir.toFile().deleteOnExit();
      for (String file : files) {
        String resource = "/fixtures/" + name + "/" + file;
        try (InputStream in = Fixtures.class.getResourceAsStream(resource)) {
          if (in == null) {
            throw new IllegalArgumentException("Missing fixture resource: " + resource);
          }
          Path target = dir.resolve(file);
          Files.copy(in, target);
          target.toFile().deleteOnExit();
        }
      }
      return dir;
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to extract fixture bundle: " + name, e);
    }
  }

  /**
   * Read a fixture text resource (e.g. an {@code input.json}) into a string.
   *
   * @param name the fixture bundle name (e.g. {@code "rbac"})
   * @param file the file name within the fixture directory (e.g. {@code "input.json"})
   * @return the file contents as a UTF-8 string
   */
  public static String read(String name, String file) {
    String resource = "/fixtures/" + name + "/" + file;
    try (InputStream in = Fixtures.class.getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalArgumentException("Missing fixture resource: " + resource);
      }
      return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read fixture resource: " + resource, e);
    }
  }

  /**
   * Return the decision from an evaluation's result set: the {@code result} value of its single
   * entry. Benchmarks call this in setup to check the fixture evaluates to what they expect, so a
   * broken load or a wrong answer fails the run instead of being timed.
   *
   * @param results the value returned by {@code PreparedQuery.eval}
   * @return the decision
   */
  public static Object decision(List<Object> results) {
    if (results.size() != 1 || !(results.get(0) instanceof Map<?, ?> entry)) {
      throw new IllegalStateException("Expected exactly one result, got: " + results);
    }
    return entry.get("result");
  }
}
