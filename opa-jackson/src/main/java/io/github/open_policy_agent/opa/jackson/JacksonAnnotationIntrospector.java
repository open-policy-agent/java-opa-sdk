package io.github.open_policy_agent.opa.jackson;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;

/**
 * Jackson-backed {@link AnnotationIntrospector}. Reads {@code @JsonProperty},
 * {@code @JsonIgnore}, {@code @JsonInclude}, {@code @JsonCreator}, {@code @JsonAutoDetect}, and
 * {@code @JsonValue} from user POJOs so the evaluator's {@code RegoMapper} can mirror Jackson's
 * binding rules.
 *
 * <p>Discovered via {@link java.util.ServiceLoader}; consumers don't reference this class
 * directly.
 */
public class JacksonAnnotationIntrospector implements AnnotationIntrospector {

  @Override
  public ClassAnnotations introspect(Class<?> clazz) {
    return new JacksonClassAnnotations(clazz);
  }

  private static final class JacksonClassAnnotations implements ClassAnnotations {
    private final Class<?> clazz;

    JacksonClassAnnotations(Class<?> clazz) {
      this.clazz = clazz;
    }

    @Override
    public Visibility fieldVisibility() {
      JsonAutoDetect ann = clazz.getAnnotation(JsonAutoDetect.class);
      if (ann == null || ann.fieldVisibility() == JsonAutoDetect.Visibility.DEFAULT) {
        return null;
      }
      switch (ann.fieldVisibility()) {
        case ANY:
          return Visibility.ANY;
        case NON_PRIVATE:
          return Visibility.NON_PRIVATE;
        case PROTECTED_AND_PUBLIC:
          return Visibility.PROTECTED_AND_PUBLIC;
        case NONE:
          return Visibility.NONE;
        case PUBLIC_ONLY:
        default:
          return Visibility.PUBLIC_ONLY;
      }
    }

    @Override
    public Method jsonValueMethod() {
      for (Method method : clazz.getDeclaredMethods()) {
        if (method.getParameterCount() == 0 && method.isAnnotationPresent(JsonValue.class)) {
          return method;
        }
      }
      return null;
    }

    @Override
    public List<Creator> creators() {
      List<Creator> creators = new ArrayList<>();
      for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
        if (isPropertiesCreator(ctor.getAnnotation(JsonCreator.class))) {
          creators.add(new Creator(ctor, parameterNames(ctor.getParameters())));
        }
      }
      for (Method method : clazz.getDeclaredMethods()) {
        if (Modifier.isStatic(method.getModifiers())
            && isPropertiesCreator(method.getAnnotation(JsonCreator.class))) {
          creators.add(new Creator(method, parameterNames(method.getParameters())));
        }
      }
      return creators;
    }

    @Override
    public PropertyAnnotations property(Method getter, Field backingField) {
      return new PropertyAnnotations(
          findPropertyName(getter, backingField),
          hasAnnotation(getter, backingField, JsonIgnore.class),
          isNonNullInclude(getter, backingField));
    }

    private static boolean isPropertiesCreator(JsonCreator jc) {
      return jc != null && jc.mode() != JsonCreator.Mode.DELEGATING;
    }

    private static List<String> parameterNames(Parameter[] params) {
      List<String> names = new ArrayList<>(params.length);
      for (Parameter param : params) {
        JsonProperty jp = param.getAnnotation(JsonProperty.class);
        names.add(jp != null ? jp.value() : null);
      }
      return names;
    }

    private static String findPropertyName(Method getter, Field backingField) {
      if (getter != null) {
        JsonProperty jp = getter.getAnnotation(JsonProperty.class);
        if (jp != null && !jp.value().isEmpty()) {
          return jp.value();
        }
      }
      if (backingField != null) {
        JsonProperty jp = backingField.getAnnotation(JsonProperty.class);
        if (jp != null && !jp.value().isEmpty()) {
          return jp.value();
        }
        // Even an empty @JsonProperty marks a field as discovered (without renaming it).
        if (backingField.isAnnotationPresent(JsonProperty.class)) {
          return backingField.getName();
        }
      }
      return null;
    }

    private static boolean isNonNullInclude(Method getter, Field backingField) {
      if (getter != null) {
        JsonInclude ji = getter.getAnnotation(JsonInclude.class);
        if (ji != null && ji.value() == JsonInclude.Include.NON_NULL) {
          return true;
        }
      }
      if (backingField != null) {
        JsonInclude ji = backingField.getAnnotation(JsonInclude.class);
        return ji != null && ji.value() == JsonInclude.Include.NON_NULL;
      }
      return false;
    }

    private static <A extends Annotation> boolean hasAnnotation(
        Method getter, Field field, Class<A> annotationType) {
      if (getter != null && getter.isAnnotationPresent(annotationType)) {
        return true;
      }
      return field != null && field.isAnnotationPresent(annotationType);
    }
  }
}
