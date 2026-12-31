plugins {
    id("servercore.java")
}

description = "Starts real Paper, Folia and Velocity servers and runs checks inside them."

/** A plugin that runs inside the test servers. One jar for all platforms. */
val testPlugin = sourceSets.create("testPlugin")

/** The jars that users install. */
val paperJar = configurations.create("paperJar") { isTransitive = false }
val velocityJar = configurations.create("velocityJar") { isTransitive = false }
val coinsJar = configurations.create("coinsJar") { isTransitive = false }
val announcerJar = configurations.create("announcerJar") { isTransitive = false }

dependencies {
    paperJar(project(":servercore-paper-plugin", "shadowRuntimeElements"))
    velocityJar(project(":servercore-proxy", "shadowRuntimeElements"))
    coinsJar(project(":servercore-examples", "coinsPluginElements"))
    announcerJar(project(":servercore-examples", "announcerExtensionElements"))
    "testPluginCompileOnly"(project(":servercore-api"))
    "testPluginCompileOnly"(project(":servercore-paper"))
    "testPluginCompileOnly"(libs.folia.api)
    "testPluginCompileOnly"(libs.velocity.api)
    testImplementation(project(":servercore-core"))
}

val testPluginJar = tasks.register<Jar>("testPluginJar") {
    archiveBaseName = "servercore-test-plugin"
    from(testPlugin.output)
    manifest.attributes("paperweight-mappings-namespace" to "mojang")
}

// Needs server jars, backends and the accepted Minecraft EULA. See CONTRIBUTING.md.
tasks.test {
    enabled = false
}

tasks.register<Test>("platformTest") {
    description = "Runs the platform tests."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    val jars = mapOf<String, FileCollection>("paper" to paperJar, "velocity" to velocityJar, "test" to files(testPluginJar),
        "coins" to coinsJar, "announcer" to announcerJar)
    jars.values.forEach { inputs.files(it) }
    jvmArgumentProviders.add { jars.map { (name, jar) -> "-Dservercore.jar.$name=${jar.singleFile}" } }
    systemProperty("servercore.workdir", temporaryDir.absolutePath)
    // Each server is a process of its own with up to 1.5 GB of memory.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "6")
    outputs.upToDateWhen { false }
}
