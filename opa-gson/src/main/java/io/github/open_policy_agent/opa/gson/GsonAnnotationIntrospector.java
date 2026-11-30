package io.github.open_policy_agent.opa.gson;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Gson-backed {@link AnnotationIntrospector}.
 *
 * <p>Gson's annotation surface is intentionally narrower than Jackson's. The mapping below
 * documents what's expressible:
 *
 * <table>
 *   <caption>SPI metadata &rarr; Gson concept</caption>
 *   <tr><th>SPI metadata</th><th>Gson equivalent</th></tr>
 *   <tr><td>{@code PropertyAnnotations.name}</td><td>{@code @SerializedName} on field (Gson does not
 *       inspect getters for the property name).</td></tr>
 *   <tr><td>{@code PropertyAnnotations.ignored}</td><td>The Java {@code transient} keyword on the field, which
 *       Gson honors. Gson has no dedicated {@code @JsonIgnore} analogue; finer-grained
 *       exclusion uses an {@code ExclusionStrategy} configured on the {@code GsonBuilder},
 *       which is out of band of the SPI.</td></tr>
 *   <tr><td>{@code PropertyAnnotations.nonNullInclude}</td><td><b>Not expressible.</b> Gson controls null
 *       inclusion globally via {@code GsonBuilder.serializeNulls()}, not per field.</td></tr>
 *   <tr><td>{@code ClassAnnotations.creators}</td><td><b>Not expressible.</b>
 *       Gson uses {@code InstanceCreator} or {@code TypeAdapter} registered on the
 *       {@code GsonBuilder}, not annotations. {@code @SerializedName} cannot target
 *       parameters either (its declared targets are {@code FIELD} and {@code METHOD}).</td></tr>
 *   <tr><td>{@code ClassAnnotations.fieldVisibility}</td><td><b>Not expressible.</b> Gson configures
 *       visibility via {@code GsonBuilder.excludeFieldsWithModifiers(...)}, not annotations.
 *       Gson's default is to serialize all non-{@code transient}, non-{@code static} fields,
 *       which corresponds to {@link Visibility#ANY}; we leave that decision to the caller and
 *       return {@code null} so JavaBean defaults apply.</td></tr>
 *   <tr><td>{@code ClassAnnotations.jsonValueMethod}</td><td><b>Not expressible.</b> Gson uses
 *       {@code @JsonAdapter} or registered {@code TypeAdapter}s, not annotations on a
 *       single value method.</td></tr>
 * </table>
 *
 * <p>The narrow expressible surface is the point of having this implementation: it shows the
 * SPI doesn't <em>force</em> a Gson backend to grow Jackson features &mdash; methods that
 * don't apply keep the {@link ClassAnnotations} defaults (null/empty/false), and {@code RegoMapper} falls back to
 * JavaBean defaults for those concerns.
 *
 * <p>Discovered via {@link java.util.ServiceLoader}; consumers don't reference this class
 * directly. Note: only one {@link AnnotationIntrospector} may be registered at a time, so
 * {@code opa-gson} and {@code opa-jackson} are mutually exclusive on the classpath.
 */
public class GsonAnnotationIntrospector implements AnnotationIntrospector {

  @Override
  public ClassAnnotations introspect(Class<?> clazz) {
    return GSON_ANNOTATIONS;
  }

  private static final ClassAnnotations GSON_ANNOTATIONS =
      new ClassAnnotations() {
        @Override
        public PropertyAnnotations property(Method getter, Field backingField) {
          if (backingField == null) {
            return PropertyAnnotations.NONE;
          }
          // Gson does not consult getters for property names; bean discovery picks them up.
          SerializedName ann = backingField.getAnnotation(SerializedName.class);
          String name = ann != null && !ann.value().isEmpty() ? ann.value() : null;
          // Gson respects the `transient` keyword (and `static`) when serializing fields.
          boolean ignored = Modifier.isTransient(backingField.getModifiers());
          return new PropertyAnnotations(name, ignored, false);
        }
      };

  /**
   * Returns true if the field carries Gson's {@link Expose @Expose} annotation. Not part of
   * the SPI &mdash; exposed for tests/diagnostics. {@code @Expose} is only meaningful when
   * the consuming {@code Gson} instance was built with
   * {@code GsonBuilder.excludeFieldsWithoutExposeAnnotation()}, which is configured outside
   * the introspector.
   */
  static boolean hasExpose(Field field) {
    return field != null && field.isAnnotationPresent(Expose.class);
  }
}
