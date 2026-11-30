package io.github.open_policy_agent.opa.gson;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector.ClassAnnotations;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector.PropertyAnnotations;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class GsonAnnotationIntrospectorTest {

  private final AnnotationIntrospector introspector = new GsonAnnotationIntrospector();

  private PropertyAnnotations prop(Class<?> clazz, Method getter, Field field) {
    return introspector.introspect(clazz).property(getter, field);
  }

  // --- findPropertyName ---

  static class FieldRenamed {
    @SerializedName("alt") public String value;
  }

  @Test
  void findPropertyName_readsSerializedNameOnField() throws Exception {
    Field field = FieldRenamed.class.getField("value");
    assertThat(prop(FieldRenamed.class, null, field).name()).isEqualTo("alt");
  }

  static class GetterRenamed {
    private String value;

    @SerializedName("ignored") // Gson does not read getters for the property name.
    public String getValue() {
      return value;
    }
  }

  @Test
  void findPropertyName_ignoresAnnotationOnGetter() throws Exception {
    // Documents the SPI gap: Gson's annotation discovery model is field-only, so a
    // @SerializedName on a getter does not influence property naming. The Jackson
    // introspector reads getters; Gson's does not.
    Method getter = GetterRenamed.class.getMethod("getValue");
    assertThat(prop(GetterRenamed.class, getter, null).name()).isNull();
  }

  static class NoAnnotation {
    public String value;

    public String getValue() {
      return value;
    }
  }

  @Test
  void findPropertyName_returnsNullWhenUnannotated() throws Exception {
    Field field = NoAnnotation.class.getField("value");
    assertThat(prop(NoAnnotation.class, null, field).name()).isNull();
    assertThat(prop(NoAnnotation.class, null, null).name()).isNull();
  }

  // --- isIgnored ---

  static class TransientField {
    public transient String secret;
    public String visible;
  }

  @Test
  void isIgnored_respectsTransientModifier() throws Exception {
    Field secret = TransientField.class.getField("secret");
    Field visible = TransientField.class.getField("visible");
    assertThat(prop(TransientField.class, null, secret).ignored()).isTrue();
    assertThat(prop(TransientField.class, null, visible).ignored()).isFalse();
  }

  @Test
  void isIgnored_returnsFalseWhenFieldNullOrUnannotated() throws Exception {
    // No equivalent of @JsonIgnore in Gson's annotation set — getters can't be ignored
    // through annotations, only through ExclusionStrategy on the builder.
    Method getter = NoAnnotation.class.getMethod("getValue");
    assertThat(prop(NoAnnotation.class, getter, null).ignored()).isFalse();
    assertThat(prop(NoAnnotation.class, null, null).ignored()).isFalse();
  }

  // --- Metadata Gson cannot express ---

  @Test
  void nonNullInclude_alwaysFalse_gsonControlsThisGlobally() throws Exception {
    // Null inclusion is a builder-level concern in Gson, not an annotation.
    Field field = NoAnnotation.class.getField("value");
    assertThat(prop(NoAnnotation.class, null, field).nonNullInclude()).isFalse();
    assertThat(prop(NoAnnotation.class, null, null).nonNullInclude()).isFalse();
  }

  @Test
  void classLevelMetadata_isEmpty_gsonHasNoCreatorVisibilityOrValueAnnotations() {
    // Creators, visibility, and @JsonValue-style methods are configured on the GsonBuilder
    // (InstanceCreator, excludeFieldsWithModifiers, TypeAdapter), not through annotations.
    ClassAnnotations annotations = introspector.introspect(FieldRenamed.class);
    assertThat(annotations.creators()).isEmpty();
    assertThat(annotations.fieldVisibility()).isNull();
    assertThat(annotations.jsonValueMethod()).isNull();
  }

  // --- @Expose helper (out-of-SPI but useful for diagnostics) ---

  static class ExposedFields {
    @Expose public String visible;
    public String hidden;
  }

  @Test
  void hasExpose_packagePrivateHelperReturnsAnnotationPresence() throws Exception {
    assertThat(GsonAnnotationIntrospector.hasExpose(ExposedFields.class.getField("visible")))
        .isTrue();
    assertThat(GsonAnnotationIntrospector.hasExpose(ExposedFields.class.getField("hidden")))
        .isFalse();
    assertThat(GsonAnnotationIntrospector.hasExpose(null)).isFalse();
  }

  record AnnotatedRecord(@SerializedName("alt") String renamed) {}

  @Test
  void recordComponentAnnotations_areVisibleOnField() throws Exception {
    final Field renamed = AnnotatedRecord.class.getDeclaredField("renamed");

    assertThat(prop(AnnotatedRecord.class, AnnotatedRecord.class.getMethod("renamed"), renamed).name())
        .isEqualTo("alt");
  }
}
