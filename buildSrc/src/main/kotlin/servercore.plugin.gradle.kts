// A module whose jar is dropped into the plugins folder of a server.
plugins {
    id("servercore.java")
    id("com.gradleup.shadow")
}

tasks.processResources {
    val values = mapOf("version" to project.version.toString())
    inputs.properties(values)
    filesMatching(listOf("plugin.yml", "velocity-plugin.json")) {
        expand(values)
    }
}

tasks.jar {
    archiveClassifier = "plain"
}

tasks.shadowJar {
    archiveBaseName = "ServerCore"
    mergeServiceFiles()
    // Other plugins bring other versions of these libraries.
    for (library in listOf("com.google.gson", "com.google.errorprone", "com.zaxxer.hikari", "org.apache.commons.pool2",
            "org.json", "org.mariadb", "org.postgresql", "org.checkerframework", "redis.clients")) {
        relocate(library, "dev.servercore.libs.$library")
    }
    dependencies {
        // Provided by Velocity, Paper and Folia.
        exclude(dependency("org.slf4j:.*"))
    }
    // The drivers are created directly. Registering them would leak them into the DriverManager of the server.
    exclude("META-INF/services/java.sql.Driver", "META-INF/maven/**", "META-INF/versions/*/module-info.class",
            "module-info.class")
    // Paper refuses jars with duplicate entries. Only service files may repeat, because they are merged.
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    manifest {
        // Tells Paper that the jar uses no server internals, so that it does not have to be remapped.
        attributes("paperweight-mappings-namespace" to "mojang")
    }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
