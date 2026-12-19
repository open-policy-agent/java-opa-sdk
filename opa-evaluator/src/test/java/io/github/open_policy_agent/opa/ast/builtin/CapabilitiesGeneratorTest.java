package io.github.open_policy_agent.opa.ast.builtin;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import io.github.open_policy_agent.opa.rego.Capabilities;

/** Test class for validating OPA builtin annotations and capabilities generation. */
public class CapabilitiesGeneratorTest {

  @Test
  public void testAllBuiltinsHaveValidAnnotations() {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();

    // All builtins should have at least a name
    for (Descriptor descriptor : capabilities.builtins) {
      assertNotNull(descriptor.name, "Builtin must have a name");
      assertFalse(descriptor.name.isEmpty(), "Builtin name cannot be empty");
    }
  }

  @Test
  public void testBuiltinsAreSortedByName() {
    // capabilities.json is checked in and diffed by CI, so generation must be reproducible.
    List<String> names =
        BuiltinRegistry.generateCapabilities().builtins.stream()
            .map(d -> d.name)
            .collect(Collectors.toList());

    assertEquals(
        names.stream().sorted().collect(Collectors.toList()),
        names,
        "Generated builtins must be sorted by name so capabilities.json is reproducible");
  }

  @Test
  public void testAnnotatedBuiltinsHaveCompleteMetadata() {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();

    List<Descriptor> annotated =
        capabilities.builtins.stream()
            .filter(d -> d.decl != null && d.decl.args != null && !d.decl.args.isEmpty())
            .collect(Collectors.toList());

    assertFalse(annotated.isEmpty(), "Should have at least some annotated builtins");

    for (Descriptor descriptor : annotated) {
      // Validate declaration exists
      assertNotNull(descriptor.decl, "Annotated builtin must have declaration");
      assertNotNull(descriptor.decl.args, "Declaration must have args list");
      assertNotNull(descriptor.decl.result, "Declaration must have result type");

      // Validate each argument has a type
      for (Descriptor.Argument arg : descriptor.decl.args) {
        assertNotNull(arg.type, "Argument must have a type: " + descriptor.name);
        assertFalse(arg.type.isEmpty(), "Argument type cannot be empty: " + descriptor.name);
      }

      // Validate result has a type
      assertNotNull(descriptor.decl.result.type, "Result must have a type: " + descriptor.name);
      assertFalse(
          descriptor.decl.result.type.isEmpty(), "Result type cannot be empty: " + descriptor.name);
    }
  }

  @Test
  public void testDynamicTypesAreValid() {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();

    for (Descriptor descriptor : capabilities.builtins) {
      if (descriptor.decl != null && descriptor.decl.args != null) {
        for (Descriptor.Argument arg : descriptor.decl.args) {
          if (arg.dynamic != null) {
            // Dynamic must have either a type OR both key and value
            boolean hasType = arg.dynamic.type != null && !arg.dynamic.type.isEmpty();
            boolean hasKeyValue = arg.dynamic.key != null && arg.dynamic.value != null;

            assertTrue(
                hasType || hasKeyValue,
                "Dynamic type must have either 'type' or 'key+value': " + descriptor.name);

            if (hasKeyValue) {
              assertNotNull(arg.dynamic.key.type, "Dynamic key must have type: " + descriptor.name);
              assertNotNull(
                  arg.dynamic.value.type, "Dynamic value must have type: " + descriptor.name);
            }
          }
        }
      }
    }
  }

  @Test
  public void testUnionTypesAreValid() {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();

    for (Descriptor descriptor : capabilities.builtins) {
      if (descriptor.decl != null && descriptor.decl.args != null) {
        for (Descriptor.Argument arg : descriptor.decl.args) {
          if (arg.of != null && !arg.of.isEmpty()) {
            // Union type should have "any" as base type
            assertEquals("any", arg.type, "Union type base should be 'any': " + descriptor.name);

            // Each union option must have a type
            for (Descriptor.Argument unionArg : arg.of) {
              assertNotNull(unionArg.type, "Union option must have type: " + descriptor.name);
              assertFalse(
                  unionArg.type.isEmpty(), "Union option type cannot be empty: " + descriptor.name);
            }
          }
        }
      }
    }
  }

  @Test
  public void testCapabilitiesJsonSerializationWorks() throws IOException {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();

    // Should be able to serialize to JSON
    String json = io.github.open_policy_agent.opa.jackson.JacksonCapabilities.toJson(capabilities);
    assertNotNull(json);
    assertFalse(json.isEmpty());

    // Should not contain JSON null values (": null") - if it does, find and report which builtin
    // has the issue
    if (json.contains(": null")) {
      // Find the problematic builtin by checking each one individually
      StringBuilder errorMsg =
          new StringBuilder("JSON contains null field values. Problematic builtins:\n");
      for (Descriptor d : capabilities.builtins) {
        String individualJson =
            io.github.open_policy_agent.opa.jackson.JacksonCapabilities.toJson(
                new Capabilities(List.of(d)));
        if (individualJson.contains(": null")) {
          errorMsg.append("  - ").append(d.name).append("\n");
          errorMsg
              .append("    JSON: ")
              .append(individualJson, 0, Math.min(200, individualJson.length()))
              .append("...\n");
        }
      }
      fail(errorMsg.toString());
    }

    // Should be able to deserialize back
    Capabilities deserialized =
        io.github.open_policy_agent.opa.jackson.JacksonCapabilities.fromJson(json);
    assertNotNull(deserialized);
    assertEquals(capabilities.builtins.size(), deserialized.builtins.size());
  }

  @Test
  public void testFeaturesAndCompilerBuiltinsAreAdvertised() {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();

    assertNotNull(capabilities.features, "Capabilities must declare supported features");
    assertTrue(
        capabilities.features.contains("rego_v1"),
        "Capabilities must declare rego_v1 so OPA accepts v1 Rego");

    List<String> names =
        capabilities.builtins.stream().map(d -> d.name).collect(Collectors.toList());
    for (String name :
        List.of("assign", "eq", "print", "rego.metadata.chain", "rego.metadata.rule")) {
      assertTrue(names.contains(name), "Capabilities must list compiler builtin: " + name);
    }
  }

  @Test
  public void testTypeStringsAreConvertedToOpaTypeObjects() throws IOException {
    Capabilities capabilities = BuiltinRegistry.generateCapabilities();
    String json = io.github.open_policy_agent.opa.jackson.JacksonCapabilities.toJson(capabilities);

    assertFalse(json.contains("array[any]"), "Generic array type must be an object, not a string");
    assertFalse(json.contains("array[number]"));
    assertFalse(json.contains("set[any]"));
    assertFalse(json.contains("set[number]"));
    assertFalse(json.contains("object|set|array"), "Union type must be an 'of' list, not a string");
    assertFalse(json.contains("set|array"));

    // count's argument is a union of array[any] and set[any] and must serialize as type objects.
    Descriptor count =
        capabilities.builtins.stream().filter(d -> d.name.equals("count")).findFirst().orElse(null);
    assertNotNull(count);
    Descriptor.Argument arg = count.decl.args.get(0);
    assertEquals("any", arg.type);
    assertNotNull(arg.of);
    assertTrue(
        arg.of.stream()
            .anyMatch(o -> "array".equals(o.type) && o.dynamic != null && "any".equals(o.dynamic.type)),
        "array[any] union member must carry a dynamic type");
    assertTrue(
        arg.of.stream()
            .anyMatch(o -> "set".equals(o.type) && o.dynamic != null && "any".equals(o.dynamic.type)),
        "set[any] union member must carry a dynamic type");

    // json.object_keys-style union ("object|set|array") must become an 'of' list with bare types.
    Descriptor objectKeys =
        capabilities.builtins.stream()
            .filter(d -> d.name.equals("object.subset"))
            .findFirst()
            .orElse(null);
    assertNotNull(objectKeys);
    Descriptor.Argument keysArg = objectKeys.decl.args.get(0);
    assertEquals("any", keysArg.type);
    assertNotNull(keysArg.of);
    assertTrue(keysArg.of.stream().anyMatch(o -> "object".equals(o.type)));
    assertTrue(keysArg.of.stream().anyMatch(o -> "set".equals(o.type)));
    assertTrue(keysArg.of.stream().anyMatch(o -> "array".equals(o.type)));

    // array of objects (object.union_n) must serialize as an array whose dynamic is an object
    // type with key/value dynamic fields, not as key/value directly on the array.
    Descriptor unionN =
        capabilities.builtins.stream()
            .filter(d -> d.name.equals("object.union_n"))
            .findFirst()
            .orElse(null);
    assertNotNull(unionN);
    Descriptor.Argument objectsArg = unionN.decl.args.get(0);
    assertEquals("array", objectsArg.type);
    assertNotNull(objectsArg.dynamic);
    assertEquals("object", objectsArg.dynamic.type);
    assertNotNull(objectsArg.dynamic.dynamic, "array of objects must nest key/value dynamic");
    assertNotNull(objectsArg.dynamic.dynamic.key);
    assertNotNull(objectsArg.dynamic.dynamic.value);
    Descriptor.Argument unionResult = unionN.decl.result;
    assertEquals("object", unionResult.type);
    assertNotNull(unionResult.dynamic);
    assertNotNull(unionResult.dynamic.key);
    assertNotNull(unionResult.dynamic.value);
    assertTrue(
        json.replaceAll("\\s", "")
            .contains(
                "\"dynamic\":{\"type\":\"object\",\"dynamic\":{\"key\":{\"type\":\"any\"},\"value\":{\"type\":\"any\"}}}"),
        "object.union_n argument must serialize as an array of objects");

    // Serialized JSON must round-trip including features, and load back into the registry
    // without choking on compiler builtins the SDK does not implement.
    Capabilities deserialized =
        io.github.open_policy_agent.opa.jackson.JacksonCapabilities.fromJson(json);
    assertEquals(capabilities.features, deserialized.features);
    BuiltinRegistry registry = BuiltinRegistry.fromCapabilities(deserialized);
    assertFalse(registry.registeredBuiltins().contains("eq"));
    assertTrue(registry.registeredBuiltins().contains("count"));
  }
}
