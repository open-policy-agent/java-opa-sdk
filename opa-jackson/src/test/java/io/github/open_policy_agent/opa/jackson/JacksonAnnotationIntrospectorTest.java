package io.github.open_policy_agent.opa.jackson;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector.Creator;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector.PropertyAnnotations;
import io.github.open_policy_agent.opa.mapper.AnnotationIntrospector.Visibility;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class JacksonAnnotationIntrospectorTest {

  private final AnnotationIntrospector introspector = new JacksonAnnotationIntrospector();

  private PropertyAnnotations prop(Class<?> clazz, Method getter, Field field) {
    return introspector.introspect(clazz).property(getter, field);
  }

  private List<Creator> creators(Class<?> clazz) {
    return introspector.introspect(clazz).creators();
  }

  // --- property name ---

  static class GetterRenamed {
    private String value;

    @JsonProperty("renamed")
    public String getValue() {
      return value;
    }
  }

  @Test
  void propertyName_readsRenameOnGetter() throws Exception {
    Method getter = GetterRenamed.class.getMethod("getValue");
    assertThat(prop(GetterRenamed.class, getter, null).name()).isEqualTo("renamed");
  }

  static class FieldRenamed {
    @JsonProperty("alt") public String value;
  }

  @Test
  void propertyName_readsRenameOnField() throws Exception {
    Field field = FieldRenamed.class.getField("value");
    assertThat(prop(FieldRenamed.class, null, field).name()).isEqualTo("alt");
  }

  static class FieldMarkedDiscovered {
    @JsonProperty public String value;
  }

  @Test
  void propertyName_emptyJsonPropertyOnFieldUsesFieldName() throws Exception {
    Field field = FieldMarkedDiscovered.class.getField("value");
    assertThat(prop(FieldMarkedDiscovered.class, null, field).name()).isEqualTo("value");
  }

  static class NoAnnotation {
    public String value;

    public String getValue() {
      return value;
    }
  }

  @Test
  void propertyName_nullWhenUnannotated() throws Exception {
    Method getter = NoAnnotation.class.getMethod("getValue");
    Field field = NoAnnotation.class.getField("value");
    assertThat(prop(NoAnnotation.class, getter, field).name()).isNull();
    assertThat(prop(NoAnnotation.class, null, null).name()).isNull();
  }

  // --- ignored ---

  static class IgnoredGetter {
    @JsonIgnore
    public String getValue() {
      return null;
    }
  }

  static class IgnoredField {
    @JsonIgnore public String value;
  }

  @Test
  void ignored_detectsAnnotationOnGetterOrField() throws Exception {
    assertThat(prop(IgnoredGetter.class, IgnoredGetter.class.getMethod("getValue"), null).ignored())
        .isTrue();
    assertThat(prop(IgnoredField.class, null, IgnoredField.class.getField("value")).ignored())
        .isTrue();
    assertThat(prop(NoAnnotation.class, NoAnnotation.class.getMethod("getValue"), null).ignored())
        .isFalse();
    assertThat(prop(NoAnnotation.class, null, null).ignored()).isFalse();
  }

  // --- non-null inclusion ---

  static class NonNullGetter {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getValue() {
      return null;
    }
  }

  static class NonNullField {
    @JsonInclude(JsonInclude.Include.NON_NULL) public String value;
  }

  static class AlwaysIncludedGetter {
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public String getValue() {
      return null;
    }
  }

  @Test
  void nonNullInclude_truthOnlyWhenNonNullPolicySet() throws Exception {
    assertThat(
            prop(NonNullGetter.class, NonNullGetter.class.getMethod("getValue"), null)
                .nonNullInclude())
        .isTrue();
    assertThat(prop(NonNullField.class, null, NonNullField.class.getField("value")).nonNullInclude())
        .isTrue();
    assertThat(
            prop(AlwaysIncludedGetter.class, AlwaysIncludedGetter.class.getMethod("getValue"), null)
                .nonNullInclude())
        .isFalse();
    assertThat(prop(NoAnnotation.class, null, null).nonNullInclude()).isFalse();
  }

  // --- creators (constructors) ---

  static class CreatorPropsCtor {
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    CreatorPropsCtor(@JsonProperty("x") String x, String unnamed) {
      this.x = x + unnamed;
    }

    final String x;
  }

  static class CreatorDelegatingCtor {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    CreatorDelegatingCtor(String x) {}
  }

  static class NoCreatorCtor {
    NoCreatorCtor(String x) {}
  }

  @Test
  void creators_constructorAcceptsPropertiesNotDelegating() throws Exception {
    List<Creator> found = creators(CreatorPropsCtor.class);
    assertThat(found).hasSize(1);
    assertThat(found.get(0).executable())
        .isEqualTo(CreatorPropsCtor.class.getDeclaredConstructor(String.class, String.class));
    // Annotated parameter yields its name; unannotated yields null.
    assertThat(found.get(0).parameterNames()).isEqualTo(Arrays.asList("x", null));

    assertThat(creators(CreatorDelegatingCtor.class)).isEmpty();
    assertThat(creators(NoCreatorCtor.class)).isEmpty();
  }

  // --- creators (static factories) ---

  static class CreatorFactory {
    @JsonCreator
    public static CreatorFactory of(@JsonProperty("v") String v) {
      return new CreatorFactory();
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static CreatorFactory delegating(String v) {
      return new CreatorFactory();
    }

    public static CreatorFactory plain(String v) {
      return new CreatorFactory();
    }
  }

  @Test
  void creators_factoryMethodAcceptsPropertiesNotDelegating() throws Exception {
    List<Creator> found = creators(CreatorFactory.class);
    assertThat(found).hasSize(1);
    assertThat(found.get(0).executable())
        .isEqualTo(CreatorFactory.class.getMethod("of", String.class));
    assertThat(found.get(0).parameterNames()).containsExactly("v");
  }

  static class CtorAndFactory {
    @JsonCreator
    static CtorAndFactory of(@JsonProperty("a") String a) {
      return new CtorAndFactory(a);
    }

    @JsonCreator
    CtorAndFactory(@JsonProperty("b") String b) {
      this.b = b;
    }

    final String b;
  }

  @Test
  void creators_constructorsListedBeforeFactories() {
    List<Creator> found = creators(CtorAndFactory.class);
    assertThat(found).hasSize(2);
    assertThat(found.get(0).parameterNames()).containsExactly("b");
    assertThat(found.get(1).parameterNames()).containsExactly("a");
  }

  // --- field visibility ---

  @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
  static class AnyVisibility {}

  @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NON_PRIVATE)
  static class NonPrivateVisibility {}

  @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.PROTECTED_AND_PUBLIC)
  static class ProtectedAndPublicVisibility {}

  @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE)
  static class NoneVisibility {}

  @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.PUBLIC_ONLY)
  static class PublicOnlyVisibility {}

  @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.DEFAULT)
  static class DefaultVisibility {}

  static class Unannotated {}

  private Visibility visibility(Class<?> clazz) {
    return introspector.introspect(clazz).fieldVisibility();
  }

  @Test
  void fieldVisibility_mapsAllJacksonLevels() {
    assertThat(visibility(AnyVisibility.class)).isEqualTo(Visibility.ANY);
    assertThat(visibility(NonPrivateVisibility.class)).isEqualTo(Visibility.NON_PRIVATE);
    assertThat(visibility(ProtectedAndPublicVisibility.class))
        .isEqualTo(Visibility.PROTECTED_AND_PUBLIC);
    assertThat(visibility(NoneVisibility.class)).isEqualTo(Visibility.NONE);
    assertThat(visibility(PublicOnlyVisibility.class)).isEqualTo(Visibility.PUBLIC_ONLY);
    // DEFAULT should yield null so the caller falls back to JavaBean conventions.
    assertThat(visibility(DefaultVisibility.class)).isNull();
    // Class without @JsonAutoDetect.
    assertThat(visibility(Unannotated.class)).isNull();
  }

  // --- @JsonValue ---

  static class WithJsonValue {
    @JsonValue
    public String single() {
      return "x";
    }

    public String other() {
      return "y";
    }
  }

  static class JsonValueWithParam {
    @JsonValue
    public String single(String suffix) {
      return "x" + suffix;
    }
  }

  @Test
  void jsonValueMethod_detectsAnnotatedNoArgMethod() throws NoSuchMethodException {
    assertThat(introspector.introspect(WithJsonValue.class).jsonValueMethod())
        .isEqualTo(WithJsonValue.class.getMethod("single"));
    assertThat(introspector.introspect(JsonValueWithParam.class).jsonValueMethod()).isNull();
    assertThat(introspector.introspect(Unannotated.class).jsonValueMethod()).isNull();
  }

  record AnnotatedRecord(
      @JsonProperty("alt") String renamed,
      @JsonIgnore String skipped,
      @JsonInclude(JsonInclude.Include.NON_NULL) String optional) {}

  @Test
  void recordComponentAnnotations_areVisibleOnAccessorAndField() throws Exception {
    final Class<?> type = AnnotatedRecord.class;

    assertThat(prop(type, type.getMethod("renamed"), type.getDeclaredField("renamed")).name())
        .isEqualTo("alt");
    assertThat(prop(type, type.getMethod("skipped"), type.getDeclaredField("skipped")).ignored())
        .isTrue();
    assertThat(
            prop(type, type.getMethod("optional"), type.getDeclaredField("optional"))
                .nonNullInclude())
        .isTrue();
  }
}
