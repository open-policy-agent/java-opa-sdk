package io.github.open_policy_agent.opa.spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;

/**
 * Helpers for loading SPI implementations via {@link ServiceLoader} with a consistent
 * "at most one provider" policy and error message.
 *
 * <p>Several SPIs in this SDK ({@code PolicyReader}, {@code BundleParser}, {@code
 * ProtoBundleDecoder}, {@code AnnotationIntrospector}) permit only a single registered
 * implementation. They differ only in how they treat the zero-implementations case — hard error,
 * {@code null}, or a fallback — which callers express by mapping the returned {@link Optional}.
 *
 * <p>Providers are looked up through two class loaders: the calling thread's context class loader,
 * which is all {@link ServiceLoader#load(Class)} uses, and the class loader that defined the SPI.
 * The context class loader alone is not enough. The SDK loads several SPIs in static initializers,
 * which run on whichever thread first touches the class, and that can be a pool thread such as the
 * {@code ForkJoinPool.commonPool()} worker that completes a bundle download. Its context class
 * loader is the system class loader, which finds no providers when the SDK's jars are not on the
 * system class path, as in a Spring Boot executable jar. The SPI's own class loader can see the
 * modules that ship with the SDK wherever they were loaded from.
 */
public final class Services {

  private Services() {}

  /**
   * Loads every registered implementation of {@code spi}, from the context class loader and the
   * SPI's own class loader. A provider class both can see is instantiated once.
   *
   * @param spi the service interface to load
   * @param <T> the service type
   * @return the implementations, those found through the context class loader first
   */
  public static <T> List<T> loadAll(Class<T> spi) {
    Map<Class<? extends T>, T> impls = new LinkedHashMap<>();
    ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
    addProviders(spi, contextLoader, impls);
    ClassLoader spiLoader = spi.getClassLoader();
    if (!Objects.equals(spiLoader, contextLoader)) {
      addProviders(spi, spiLoader, impls);
    }
    return new ArrayList<>(impls.values());
  }

  /**
   * Loads the single registered implementation of {@code spi}, if any.
   *
   * @param spi the service interface to load
   * @param <T> the service type
   * @return the sole implementation, or {@link Optional#empty()} if none is registered
   * @throws IllegalStateException if more than one implementation is registered
   */
  public static <T> Optional<T> loadAtMostOne(Class<T> spi) {
    List<T> impls = loadAll(spi);
    if (impls.size() > 1) {
      StringBuilder names = new StringBuilder();
      for (int i = 0; i < impls.size(); i++) {
        if (i > 0) {
          names.append(", ");
        }
        names.append(impls.get(i).getClass().getName());
      }
      throw new IllegalStateException(
          "Multiple "
              + spi.getSimpleName()
              + " implementations found on the classpath: "
              + names
              + ". Only one provider may be registered.");
    }
    return impls.isEmpty() ? Optional.empty() : Optional.of(impls.get(0));
  }

  // Keyed by provider class, so a provider already found through another loader is not
  // instantiated again.
  private static <T> void addProviders(
      Class<T> spi, ClassLoader loader, Map<Class<? extends T>, T> impls) {
    for (ServiceLoader.Provider<T> provider : ServiceLoader.load(spi, loader).stream().toList()) {
      impls.computeIfAbsent(provider.type(), type -> provider.get());
    }
  }
}
