plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

dependencies {
    api(project(":opa-evaluator"))

    implementation("org.semver4j:semver4j:6.2.0")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}
