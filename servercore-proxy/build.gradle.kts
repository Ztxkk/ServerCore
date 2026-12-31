plugins {
    id("servercore.plugin")
}

description = "Velocity plugin."

dependencies {
    implementation(project(":servercore-core"))
    compileOnly(libs.velocity.api)
}

tasks.shadowJar {
    archiveClassifier = "velocity"
}
