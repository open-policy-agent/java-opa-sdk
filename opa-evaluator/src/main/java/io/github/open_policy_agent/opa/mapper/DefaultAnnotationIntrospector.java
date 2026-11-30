package io.github.open_policy_agent.opa.mapper;

/**
 * Bean-only {@link AnnotationIntrospector}: returns no overrides, so callers fall back to standard
 * JavaBean property discovery. Used when no Jackson implementation is on the classpath.
 */
final class DefaultAnnotationIntrospector implements AnnotationIntrospector {

  @Override
  public ClassAnnotations introspect(Class<?> clazz) {
    return ClassAnnotations.NONE;
  }
}
