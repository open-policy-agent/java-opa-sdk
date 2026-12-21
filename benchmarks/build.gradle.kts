import java.util.zip.ZipFile

plugins {
    `java-library`
    id("me.champeau.jmh") version "0.7.4"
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

    // Jackson reads the fixtures' input.json and writes the generated inventory data. Keep the BOM
    // version in step with opa-jackson's so the benchmarks run against the Jackson the SDK ships.
    jmh(platform("tools.jackson:jackson-bom:3.1.10"))
    jmh("tools.jackson.core:jackson-databind")

    // Declared (rather than left to the plugin) so the version lives in the catalog, where
    // Dependabot tracks it; jmhVersion below reuses it for the generator and annotation processor.
    jmh(libs.jmh.core)
}

jmh {
    // Sensible defaults for a quick, reproducible run. Override on the command line, e.g.
    //   ./gradlew :benchmarks:jmh -Pjmh.include=EvaluatorBenchmark
    // For a fast smoke check, shrink the run:
    //   ./gradlew :benchmarks:jmh -Pjmh.fork=1 -Pjmh.warmupIterations=1 -Pjmh.iterations=1 -Pjmh.time=1s
    jmhVersion = libs.versions.jmh.get()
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

// jmhJar copies every runtime jar's META-INF/services files in side by side, and ServiceLoader reads
// only one copy of each, so `java -jar` on it would find one BuiltinProvider out of nine (and lose
// Jackson's services too). Merge each service file's entries into a single copy instead.
val jmhServices = layout.buildDirectory.dir("jmh-services")
val mergeJmhServiceFiles = tasks.register("mergeJmhServiceFiles") {
    inputs.files(configurations.named("jmhRuntimeClasspath"))
    outputs.dir(jmhServices)
    doLast {
        val merged = sortedMapOf<String, LinkedHashSet<String>>()
        inputs.files.filter { it.isFile && it.name.endsWith(".jar") }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("META-INF/services/") }
                    .forEach { entry ->
                        val impls = zip.getInputStream(entry).bufferedReader().readLines()
                            .map { it.substringBefore('#').trim() }
                            .filter { it.isNotEmpty() }
                        merged.getOrPut(entry.name) { linkedSetOf() }.addAll(impls)
                    }
            }
        }
        val root = outputs.files.singleFile
        root.deleteRecursively()
        merged.forEach { (name, impls) ->
            val file = root.resolve(name)
            file.parentFile.mkdirs()
            file.writeText(impls.joinToString("\n", postfix = "\n"))
        }
    }
}

tasks.named<Jar>("jmhJar") {
    val mergedRoot = jmhServices.get().asFile
    from(mergeJmhServiceFiles)
    // Drop the per-jar copies; the merged ones replace them.
    eachFile {
        if (path.startsWith("META-INF/services/") && !file.startsWith(mergedRoot)) {
            exclude()
        }
    }
}
