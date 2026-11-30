package io.github.open_policy_agent.opa.mapper;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * SPI for resolving annotation-driven property metadata on user POJOs without binding the
 * evaluator to a specific JSON library. Implementations may inspect Jackson, Gson, or any other
 * annotation set; the evaluator's mapper consults this introspector when discovering properties,
 * creators, and visibility.
 *
 * <p>The mapper makes a single {@link #introspect(Class)} call per class and reads everything it
 * needs from the returned {@link ClassAnnotations}. Class-level facts (creators, visibility, value
 * method) are resolved once there; property-level facts are answered lazily through {@link
 * ClassAnnotations#property(Method, Field)}, so an implementation never has to resolve more than
 * the mapper asks for.
 *
 * <p>Discovered via {@link java.util.ServiceLoader}. The {@code opa-jackson} module provides a
 * Jackson-aware implementation. If no implementation is found, {@link DefaultAnnotationIntrospector}
 * is used, which honors only standard JavaBean conventions.
 */
public interface AnnotationIntrospector {

  /** Resolve the annotation metadata for {@code clazz}. Never returns {@code null}. */
  ClassAnnotations introspect(Class<?> clazz);

  /**
   * Annotation metadata for a single class. Every method has a default that reports "no
   * annotation", so implementations override only what their annotation set can express.
   */
  interface ClassAnnotations {

    /** Metadata for a class with no annotations at all. */
    ClassAnnotations NONE = new ClassAnnotations() {};

    /** Field-visibility override declared on the class, or {@code null} for the default. */
    default Visibility fieldVisibility() {
      return null;
    }

    /**
     * The zero-argument method marked as the single JSON value for the type, or {@code null}.
     */
    default Method jsonValueMethod() {
      return null;
    }

    /**
     * Annotated creators (non-delegating constructors first, then static factory methods), in
     * preference order. Empty if none.
     */
    default List<Creator> creators() {
      return List.of();
    }

    /**
     * Annotation metadata for a property. Either {@code getter} or {@code backingField} may be
     * null. Never returns {@code null}.
     */
    default PropertyAnnotations property(Method getter, Field backingField) {
      return PropertyAnnotations.NONE;
    }
  }

  /** Annotation-driven overrides for one property. */
  final class PropertyAnnotations {

    /** No overrides. */
    public static final PropertyAnnotations NONE = new PropertyAnnotations(null, false, false);

    private final String name;
    private final boolean ignored;
    private final boolean nonNullInclude;

    /**
     * @param name JSON name override, or {@code null}/empty if the bean-derived name applies
     * @param ignored whether the property is annotated as ignored
     * @param nonNullInclude whether the property is annotated to be omitted when null
     */
    public PropertyAnnotations(String name, boolean ignored, boolean nonNullInclude) {
      this.name = name;
      this.ignored = ignored;
      this.nonNullInclude = nonNullInclude;
    }

    public String name() {
      return name;
    }

    public boolean ignored() {
      return ignored;
    }

    public boolean nonNullInclude() {
      return nonNullInclude;
    }
  }

  /** An annotated constructor or static factory method with its parameter JSON names. */
  final class Creator {
    private final Executable executable;
    private final List<String> parameterNames;

    /**
     * @param executable the constructor or static factory method
     * @param parameterNames JSON name per parameter, in order; {@code null} or empty for a
     *     parameter that carries no name annotation (which disqualifies the creator)
     */
    public Creator(Executable executable, List<String> parameterNames) {
      this.executable = executable;
      this.parameterNames = parameterNames;
    }

    public Executable executable() {
      return executable;
    }

    public List<String> parameterNames() {
      return parameterNames;
    }
  }

  /** Field-visibility levels (matches Jackson's {@code JsonAutoDetect.Visibility} semantics). */
  enum Visibility {
    ANY,
    NON_PRIVATE,
    PROTECTED_AND_PUBLIC,
    PUBLIC_ONLY,
    NONE
  }
}
