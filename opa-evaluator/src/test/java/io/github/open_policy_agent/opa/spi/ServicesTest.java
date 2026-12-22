package io.github.open_policy_agent.opa.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import io.github.open_policy_agent.opa.ast.builtin.BuiltinProvider;
import io.github.open_policy_agent.opa.ir.PolicyReader;

/**
 * Tests that SPI lookups do not depend on the calling thread's context class loader.
 *
 * <p>The SDK loads several SPIs in static initializers, which run on whichever thread first touches
 * the class. That can be a pool thread whose context class loader is the system class loader, which
 * cannot see the SDK's jars when they are not on the system class path, as in a Spring Boot
 * executable jar. The platform class loader stands in for it here: it cannot see the test class
 * path, where {@code opa-jackson} registers a {@link PolicyReader}.
 */
class ServicesTest {

  @Test
  void loadAtMostOne_contextLoaderCannotSeeProvider_stillFindsIt() {
    Optional<PolicyReader> reader =
        withContextLoader(
            ClassLoader.getPlatformClassLoader(), () -> Services.loadAtMostOne(PolicyReader.class));

    assertTrue(reader.isPresent(), "the PolicyReader registered by opa-jackson should be found");
  }

  @Test
  void loadAtMostOne_providerVisibleToBothLoaders_isReturnedOnce() throws IOException {
    // A child of the SPI's own loader sees the same provider class through delegation. It is one
    // implementation found twice, not two implementations.
    try (URLClassLoader child = new URLClassLoader(new URL[0], PolicyReader.class.getClassLoader())) {
      Optional<PolicyReader> reader =
          withContextLoader(child, () -> Services.loadAtMostOne(PolicyReader.class));

      assertTrue(reader.isPresent(), "the PolicyReader registered by opa-jackson should be found");
    }
  }

  @Test
  void loadAll_contextLoaderCannotSeeProviders_findsTheSameProviders() {
    // BuiltinRegistry builds its builtins from these once, in a static initializer, so a lookup
    // that came up short would leave every opa-builtins-* builtin missing for the life of the JVM.
    Set<Class<?>> expected = providerClasses(Services.loadAll(BuiltinProvider.class));
    assertFalse(expected.isEmpty(), "opa-builtins registers BuiltinProviders on the test classpath");

    Set<Class<?>> found =
        withContextLoader(
            ClassLoader.getPlatformClassLoader(),
            () -> providerClasses(Services.loadAll(BuiltinProvider.class)));

    assertEquals(expected, found);
  }

  private static Set<Class<?>> providerClasses(List<?> providers) {
    Set<Class<?>> classes = new HashSet<>();
    for (Object provider : providers) {
      assertTrue(classes.add(provider.getClass()), "provider listed twice: " + provider.getClass());
    }
    return classes;
  }

  private static <T> T withContextLoader(ClassLoader loader, Supplier<T> action) {
    Thread thread = Thread.currentThread();
    ClassLoader previous = thread.getContextClassLoader();
    thread.setContextClassLoader(loader);
    try {
      return action.get();
    } finally {
      thread.setContextClassLoader(previous);
    }
  }
}
