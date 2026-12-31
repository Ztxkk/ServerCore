// Shared settings of every Java module.
plugins {
    java
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

java {
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    // Any JDK 21+ can build the project; the bytecode and the visible JDK API stay at Java 21.
    options.release = 21
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-classfile,-serial,-requires-automatic", "-parameters"))
}

dependencies {
    "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
    "testImplementation"(libs.findLibrary("junit-jupiter").get())
    "testRuntimeOnly"(libs.findLibrary("junit-launcher").get())
    "testRuntimeOnly"(libs.findLibrary("slf4j-simple").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.withType<Jar>().configureEach {
    from(rootProject.layout.projectDirectory.file("LICENSE"), rootProject.layout.projectDirectory.file("NOTICE"))
}

// Jars with libraries. The libraries bring files with the same names, of which only one would be left.
tasks.withType<Jar>().matching { it.name == "shadowJar" }.configureEach {
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*")
    from(rootProject.layout.projectDirectory.file("THIRD-PARTY.md"))
    from(rootProject.layout.projectDirectory.dir("licenses")) {
        into("licenses")
    }
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
