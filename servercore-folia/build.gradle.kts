plugins {
    id("servercore.library")
}

description = "Folia adapter. Contains only what differs from Paper."

dependencies {
    implementation(project(":servercore-core"))
    implementation(project(":servercore-paper"))
    compileOnly(libs.folia.api)
}
