plugins {
    id("servercore.java")
}

description = "Benchmarks. Results and how to repeat them are in docs/benchmarks.md."

dependencies {
    implementation(project(":servercore-core"))
    implementation(libs.jmh.core)
    annotationProcessor(libs.jmh.processor)
    runtimeOnly(libs.slf4j.simple)
}

tasks.register<JavaExec>("microBenchmark") {
    description = "Measures encoding and signing with JMH."
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.openjdk.jmh.Main"
    args("-f", "1", "-wi", "3", "-w", "1s", "-i", "5", "-r", "1s", "-prof", "gc")
}

tasks.register<JavaExec>("systemBenchmark") {
    description = "Measures messaging, storage and registry against real servers (SERVERCORE_TEST_* variables)."
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "dev.servercore.benchmarks.SystemBenchmark"
    systemProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
}
