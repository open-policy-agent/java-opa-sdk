plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

dependencies {
    api(project(":opa-evaluator"))

    implementation(platform("tools.jackson:jackson-bom:3.1.9"))
    implementation("tools.jackson.core:jackson-databind")
    implementation("tools.jackson.dataformat:jackson-dataformat-yaml")
    // GoYaml reads data.yaml from snakeyaml-engine's event stream, so its version is part of the
    // digest; yaml-digest-cases.txt (YamlDigestCasesTest) checks every bump against OPA.
    implementation("org.snakeyaml:snakeyaml-engine:3.0.1")
    implementation("org.apache.commons:commons-compress:1.28.0")
    // opa-jackson provides the PolicyReader/BundleParser SPI implementations and the
    // RegoValueModule. Test code in this module bridges JsonNode <-> RegoObject via that module.
    runtimeOnly(project(":opa-jackson"))

    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testImplementation("org.junit.jupiter:junit-jupiter-params:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testImplementation("org.mockito:mockito-core:5.24.0")
    testImplementation(project(":opa-jackson"))
    // opa-proto provides the ProtoBundleDecoder SPI used to read proto-format bundles.
    testImplementation(project(":opa-proto"))
}

tasks.processResources {
    val sdkVersion = project.version.toString()
    inputs.property("sdkVersion", sdkVersion)
    filesMatching("**/sdk-version.properties") {
        expand("version" to sdkVersion)
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("sdk.version", project.version.toString())
    // Print assertion messages in CI logs; the status tests put the report they read in them.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}