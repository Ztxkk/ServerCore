plugins {
    id("servercore.java")
}

description = "A Paper/Folia plugin and a platform independent extension that use the public API."

dependencies {
    compileOnly(project(":servercore-paper"))
    compileOnly(libs.paper.api)
    // A real plugin shades the SDK and relocates it.
    implementation(project(":servercore-sdk"))
}

// Two artifacts from one module, because each example is only a few classes.
val coinsPlugin = tasks.register<Jar>("coinsPlugin") {
    description = "Builds the example plugin for the plugins folder of Paper and Folia."
    archiveBaseName = "example-coins"
    from(sourceSets.main.get().output) { include("dev/servercore/examples/coins/**") }
    from(project(":servercore-sdk").layout.buildDirectory.dir("classes/java/main")) { include("dev/servercore/sdk/Results.class") }
    from("src/main/coins")
    dependsOn(":servercore-sdk:classes")
    manifest.attributes("paperweight-mappings-namespace" to "mojang")
}

val announcerExtension = tasks.register<Jar>("announcerExtension") {
    description = "Builds the example extension for the extensions folder of ServerCore."
    archiveBaseName = "example-announcer"
    from(sourceSets.main.get().output) { include("dev/servercore/examples/announcer/**") }
    from("src/main/announcer")
}

tasks.assemble {
    dependsOn(coinsPlugin, announcerExtension)
}

// Lets the platform tests install the examples on real servers.
for (example in listOf(coinsPlugin, announcerExtension)) {
    configurations.create("${example.name}Elements") {
        isCanBeResolved = false
        outgoing.artifact(example)
    }
}
