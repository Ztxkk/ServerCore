plugins {
    id("servercore.plugin")
}

description = "One plugin jar for Paper and Folia."

dependencies {
    implementation(project(":servercore-core"))
    implementation(project(":servercore-paper"))
    implementation(project(":servercore-folia"))
    compileOnly(libs.paper.api)
}

tasks.shadowJar {
    archiveClassifier = "paper"
}
