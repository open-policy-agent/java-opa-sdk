package io.github.open_policy_agent.opa.ast.builtin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.Capabilities;
import io.github.open_policy_agent.opa.rego.EvaluationContext;

/** Generates Capabilities from @OpaBuiltin annotations on builtin implementation methods. */
public class CapabilitiesGenerator {

  /** Scan all builtin classes and generate a Capabilities object from their annotations. */
  public static Capabilities generateCapabilities(
      Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtinMap) {

    Capabilities capabilities = new Capabilities();
    List<Descriptor> descriptors = new ArrayList<>();

    // Build a map of builtin names to their annotations
    Map<String, OpaBuiltin> annotationMap = scanBuiltinAnnotations();

    // For each builtin in the map, try to find its annotation. Iterate in sorted order so the
    // generated capabilities are byte-for-byte reproducible: capabilities.json is checked in and
    // diffed in CI, and builtinMap has no defined iteration order.
    TreeSet<String> names = new TreeSet<>(builtinMap.keySet());
    names.addAll(COMPILER_BUILTINS.keySet());
    for (String builtinName : names) {
      OpaBuiltin annotation = annotationMap.get(builtinName);
      if (annotation != null) {
        Descriptor desc = createDescriptorFromAnnotation(annotation);
        descriptors.add(desc);
      } else if (COMPILER_BUILTINS.containsKey(builtinName)) {
        // Builtins implemented by the compiler/planner in OPA rather than by this SDK.
        descriptors.add(COMPILER_BUILTINS.get(builtinName));
      } else {
        // Create minimal descriptor for unannotated builtins
        descriptors.add(new Descriptor(builtinName));
      }
    }

    capabilities.builtins = descriptors;
    // OPA's loader rejects v1 Rego unless capabilities declare the rego_v1 feature.
    capabilities.features = List.of("rego_v1");

    return capabilities;
  }

  /** Builtins handled by OPA's compiler/planner; listed in capabilities for parity with OPA. */
  private static final Map<String, Descriptor> COMPILER_BUILTINS = createCompilerBuiltins();

  private static Map<String, Descriptor> createCompilerBuiltins() {
    Map<String, Descriptor> map = new HashMap<>();
    map.put("assign", binaryOperator("assign", ":="));
    map.put("eq", binaryOperator("eq", "="));

    Descriptor print = new Descriptor();
    print.name = "print";
    print.decl = new Descriptor.Declaration();
    print.decl.type = "function";
    print.decl.variadic = new Descriptor.Argument("any");
    map.put("print", print);

    Descriptor metadataChain = new Descriptor();
    metadataChain.name = "rego.metadata.chain";
    metadataChain.decl = new Descriptor.Declaration();
    metadataChain.decl.type = "function";
    metadataChain.decl.result = new Descriptor.Argument("array");
    metadataChain.decl.result.dynamic = new Descriptor.Dynamic("any");
    map.put("rego.metadata.chain", metadataChain);

    Descriptor metadataRule = new Descriptor();
    metadataRule.name = "rego.metadata.rule";
    metadataRule.decl = new Descriptor.Declaration();
    metadataRule.decl.type = "function";
    metadataRule.decl.result = new Descriptor.Argument("any");
    map.put("rego.metadata.rule", metadataRule);

    return map;
  }

  private static Descriptor binaryOperator(String name, String infix) {
    Descriptor descriptor = new Descriptor();
    descriptor.name = name;
    descriptor.decl = new Descriptor.Declaration();
    descriptor.decl.type = "function";
    descriptor.decl.args =
        new ArrayList<>(List.of(new Descriptor.Argument("any"), new Descriptor.Argument("any")));
    descriptor.decl.result = new Descriptor.Argument("boolean");
    descriptor.infix = infix;
    return descriptor;
  }

  /** Scan all builtin implementation classes for @OpaBuiltin annotations */
  private static Map<String, OpaBuiltin> scanBuiltinAnnotations() {
    Map<String, OpaBuiltin> annotationMap = new HashMap<>();

    // Scan statically-registered builtin classes
    for (Class<?> clazz : BuiltinRegistry.BUILTIN_CLASSES) {
      scanClass(clazz, annotationMap);
    }

    // Scan ServiceLoader-discovered provider classes
    for (BuiltinProvider provider : ServiceLoader.load(BuiltinProvider.class)) {
      scanClass(provider.getClass(), annotationMap);
    }

    return annotationMap;
  }

  private static void scanClass(Class<?> clazz, Map<String, OpaBuiltin> out) {
    for (Method method : clazz.getDeclaredMethods()) {
      OpaBuiltin annotation = method.getAnnotation(OpaBuiltin.class);
      if (annotation != null) {
        out.put(annotation.name(), annotation);
      }
    }
    // Builtins are often implemented by methods on nested holder classes; their annotations are
    // not visible through the enclosing class's declared methods.
    for (Class<?> nested : clazz.getDeclaredClasses()) {
      scanClass(nested, out);
    }
  }

  /** Create a Descriptor from an @OpaBuiltin annotation */
  private static Descriptor createDescriptorFromAnnotation(OpaBuiltin annotation) {
    Descriptor descriptor = new Descriptor();
    descriptor.name = annotation.name();

    // Set description if provided
    String desc = annotation.description();
    if (!desc.isEmpty()) {
      descriptor.description = desc;
    }

    // Set categories if provided
    String[] cats = annotation.categories();
    if (cats.length > 0) {
      descriptor.categories = java.util.Arrays.asList(cats);
    }

    // Create declaration
    Descriptor.Declaration decl = new Descriptor.Declaration();

    // Convert arg annotations to Argument objects
    decl.args = new ArrayList<>();
    OpaType[] argTypes = annotation.args();
    for (OpaType argAnnotation : argTypes) {
      decl.args.add(convertOpaTypeToArgument(argAnnotation));
    }

    // Set result type from OpaType annotation
    OpaType resultAnnotation = annotation.result();
    decl.result = convertOpaTypeToArgument(resultAnnotation);

    // Always set decl, even if args is empty
    descriptor.decl = decl;

    // Set infix if applicable
    String inf = annotation.infix();
    if (!inf.isEmpty()) {
      descriptor.infix = inf;
    }

    // Set nondeterministic flag if true
    if (annotation.nondeterministic()) {
      descriptor.nondeterministic = true;
    }

    return descriptor;
  }

  /** Convert an @OpaType annotation to a Descriptor.Argument */
  private static Descriptor.Argument convertOpaTypeToArgument(OpaType opaType) {
    Descriptor.Argument arg;

    // Handle either single type or union of types
    if (!opaType.type().isEmpty()) {
      arg = parseTypeString(opaType.type());
    } else if (opaType.of().length > 0) {
      // Union type - create 'of' array
      arg = new Descriptor.Argument();
      arg.type = "any"; // Union types use "any" as the base type
      arg.of = new ArrayList<>();
      for (OpaVal val : opaType.of()) {
        arg.of.add(parseTypeString(val.value()));
      }
    } else {
      // Default to "any" if neither is specified
      arg = new Descriptor.Argument("any");
    }

    // Set name if provided
    if (!opaType.name().isEmpty()) {
      arg.name = opaType.name();
    }

    // Set description if provided
    if (!opaType.description().isEmpty()) {
      arg.description = opaType.description();
    }

    // Handle dynamic type if specified
    OpaDynamic dynamicAnnotation = opaType.dynamic();
    if (!dynamicAnnotation.type().isEmpty()) {
      // Simple dynamic type (e.g., array with element type)
      arg.dynamic = new Descriptor.Dynamic(dynamicAnnotation.type());
    } else if (!dynamicAnnotation.keyType().isEmpty() || !dynamicAnnotation.valueType().isEmpty()) {
      // Key-value dynamic type (e.g., object with key/value types)
      Descriptor.Argument keyArg = new Descriptor.Argument(dynamicAnnotation.keyType());
      Descriptor.Argument valueArg = new Descriptor.Argument(dynamicAnnotation.valueType());
      if ("array".equals(arg.type)) {
        // OPA expects dynamic on an array to be the element type; keyType/valueType on an array
        // therefore describes an array of objects. e.g. array of objects with any key/value.
        arg.dynamic =
            new Descriptor.Dynamic("object", new Descriptor.Dynamic(keyArg, valueArg));
      } else {
        arg.dynamic = new Descriptor.Dynamic(keyArg, valueArg);
      }
    }

    return arg;
  }

  /**
   * Parse an annotation type string into OPA's type object format. Supports unions ("set|array")
   * and generic collections ("array[any]"), e.g. {@code array[any]} becomes
   * {@code {"type":"array","dynamic":{"type":"any"}}}.
   */
  private static Descriptor.Argument parseTypeString(String type) {
    if (type.contains("|")) {
      Descriptor.Argument union = new Descriptor.Argument();
      union.type = "any";
      union.of = new ArrayList<>();
      for (String option : type.split("\\|")) {
        union.of.add(parseTypeString(option.trim()));
      }
      return union;
    }
    int open = type.indexOf('[');
    if (open > 0 && type.endsWith("]")) {
      Descriptor.Argument arg = new Descriptor.Argument();
      arg.type = type.substring(0, open).trim();
      arg.dynamic = new Descriptor.Dynamic(type.substring(open + 1, type.length() - 1).trim());
      return arg;
    }
    return new Descriptor.Argument(type);
  }

  /** Generate a list of all builtin names from annotations */
  public static List<String> getAllBuiltinNames(
      Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtinMap) {
    return builtinMap.keySet().stream().sorted().collect(Collectors.toList());
  }
}
