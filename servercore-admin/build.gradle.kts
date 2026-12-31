plugins {
    id("servercore.java")
    id("com.gradleup.shadow")
}

description = "Optional administration service: authenticated HTTP API, metrics, history and dashboard."

dependencies {
    implementation(project(":servercore-core"))
    runtimeOnly(libs.slf4j.simple)
}

tasks.jar {
    archiveClassifier = "plain"
}

tasks.shadowJar {
    archiveBaseName = "ServerCore"
    archiveClassifier = "admin"
    mergeServiceFiles()
    exclude("META-INF/maven/**", "META-INF/versions/*/module-info.class", "module-info.class")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    manifest {
        attributes("Main-Class" to "dev.servercore.admin.AdminMain", "Implementation-Version" to project.version.toString())
    }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
