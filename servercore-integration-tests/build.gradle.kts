plugins {
    id("servercore.java")
}

description = "Tests against real Redis, MariaDB and PostgreSQL servers."

dependencies {
    testImplementation(project(":servercore-core"))
    testImplementation(project(":servercore-admin"))
    testImplementation(libs.testcontainers)
    testRuntimeOnly(libs.slf4j.simple)
    testImplementation(libs.testcontainers.mariadb)
    testImplementation(libs.testcontainers.postgresql)
}

// Needs Docker, or the SERVERCORE_TEST_* variables described in CONTRIBUTING.md. Not part of "check", so that
// a missing backend never looks like a passed test.
tasks.test {
    enabled = false
}

tasks.register<Test>("integrationTest") {
    description = "Runs the integration tests."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    systemProperty("org.slf4j.simpleLogger.defaultLogLevel", providers.gradleProperty("testLogLevel").getOrElse("warn"))
    systemProperty("org.slf4j.simpleLogger.showDateTime", "true")
    systemProperty("org.slf4j.simpleLogger.dateTimeFormat", "HH:mm:ss.SSS")
    // Every test uses its own network name and table prefix, so tests can run side by side.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    outputs.upToDateWhen { false }
}
