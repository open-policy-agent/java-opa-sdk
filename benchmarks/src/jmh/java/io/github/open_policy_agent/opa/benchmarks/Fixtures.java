package io.github.open_policy_agent.opa.benchmarks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads benchmark fixtures (compiled policy bundles and their inputs) from the module's classpath
 * resources.
 *
 * <p>Bundles live under {@code src/jmh/resources/fixtures/<name>/} and contain the files a
 * {@link io.github.open_policy_agent.opa.bundle.FileSystemBundleLoader} expects: a compiled
 * {@code plan.json}, an optional {@code data.json}, and an optional {@code .manifest}. The
 * {@code plan.json} files are produced with {@code opa build -t plan} (see the module README), so
 * runs are reproducible without an OPA toolchain on the machine running the benchmarks.
 *
 * <p>Because {@code FileSystemBundleLoader} reads from a real directory rather than the classpath,
 * {@link #extractBundle(String)} copies the bundle's files out to a temporary directory.
 */
public final class Fixtures {

  /** Files that make up a bundle on disk, in the order a loader consumes them. */
  private static final String[] BUNDLE_FILES = {"plan.json", "data.json", ".manifest"};

  private Fixtures() {}

  /**
   * Copy the named bundle's files to a fresh temporary directory and return that directory. The
   * directory (and its contents) is deleted when the JVM exits.
   *
   * @param name the fixture bundle name (e.g. {@code "rbac"})
   * @return the temporary directory containing the bundle files
   */
  public static Path extractBundle(String name) {
    try {
      Path dir = Files.createTempDirectory("opa-bench-" + name + "-");
      dir.toFile().deleteOnExit();
      for (String file : BUNDLE_FILES) {
        String resource = "/fixtures/" + name + "/" + file;
        try (InputStream in = Fixtures.class.getResourceAsStream(resource)) {
          if (in == null) {
            continue; // optional file (e.g. no data.json for this bundle)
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
}
