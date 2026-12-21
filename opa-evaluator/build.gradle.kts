plugins {
    // Apply the java-library plugin for API and implementation separation.
    `java-library`
}

repositories {
    // Use Maven Central for resolving dependencies.
    mavenCentral()
}

dependencies {
    // The evaluator has no direct dependency on a JSON library. JSON IO is provided by external
    // modules through SPIs (see Engine javadoc); opa-jackson is one such implementation, used here
    // for testing.
    testImplementation(project(":opa-jackson"))
    testImplementation(platform("tools.jackson:jackson-bom:3.1.10"))
    testImplementation("tools.jackson.core:jackson-databind")
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testImplementation("org.junit.jupiter:junit-jupiter-params:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
    testImplementation("org.json:json:20261213")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testImplementation("org.skyscreamer:jsonassert:1.5.3")
    testImplementation("org.mockito:mockito-core:5.25.0")
    testImplementation(project(":opa-builtins"))
}

tasks.test {
    useJUnitPlatform()
    // The jsonpatch/json_patch_tests fixture evaluates the whole upstream JSON Patch spec suite
    // inside one policy, building every case into comprehensions. That exceeds Gradle's default
    // 512m test heap; 1g is enough today, so this leaves some headroom.
    maxHeapSize = "2g"
}

// Apply a specific Java toolchain to ease working on different environments.
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}