plugins {
    `java-library`
    id("me.champeau.jmh") version "0.7.3"
}

repositories {
    mavenCentral()
}

fun intProp(name: String, default: Int): Int =
    (project.findProperty(name) as String?)?.toInt() ?: default

dependencies {
    // The evaluator hot path and its JSON provider. opa-jackson supplies the PolicyReader,
    // BundleParser, and AnnotationIntrospector SPIs the evaluator discovers via ServiceLoader,
    // so it is the active JSON adapter for bundle loading and POJO mapping.
    jmh(project(":opa-evaluator"))
    jmh(project(":opa-jackson"))

    // Builtin implementations (crypto, regex, ...) are discovered via ServiceLoader. Required
    // for the builtin-invocation benchmarks and any policy that calls them.
    jmh(project(":opa-builtins"))

    // Raw JSON libraries for the adapter comparison. opa-jackson wraps Jackson and opa-gson wraps
    // Gson; both cannot register their AnnotationIntrospector SPI on the same classpath (the
    // evaluator rejects duplicate providers), so the adapter benchmark exercises the underlying
    // libraries directly on identical inputs rather than pulling in opa-gson.
    jmh("com.fasterxml.jackson.core:jackson-databind:2.22.1")
    jmh("com.google.code.gson:gson:2.14.0")
}

jmh {
    // Sensible defaults for a quick, reproducible run. Override on the command line, e.g.
    //   ./gradlew :benchmarks:jmh -Pjmh.include=EvaluatorBenchmark
    // For a fast smoke check, shrink the run:
    //   ./gradlew :benchmarks:jmh -Pjmh.fork=1 -Pjmh.warmupIterations=1 -Pjmh.iterations=1 -Pjmh.time=1s
    jmhVersion = "1.37"
    warmupIterations = intProp("jmh.warmupIterations", 3)
    iterations = intProp("jmh.iterations", 5)
    fork = intProp("jmh.fork", 2)
    timeOnIteration = project.findProperty("jmh.time")?.toString() ?: "10s"
    warmup = project.findProperty("jmh.time")?.toString() ?: "10s"
    resultFormat = "JSON"
    resultsFile = layout.buildDirectory.file("results/jmh/results.json")
    if (project.hasProperty("jmh.include")) {
        includes = listOf(project.property("jmh.include") as String)
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

// Benchmark sources are internal tooling: they are never published and intentionally perform
// "pointless" work (feeding results to a Blackhole), so the project-wide Checkstyle/PMD gates add
// friction without value here. Disable them for this module only.
tasks.withType<Checkstyle>().configureEach { enabled = false }
tasks.withType<Pmd>().configureEach { enabled = false }
