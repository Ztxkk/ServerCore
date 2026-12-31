plugins {
    id("servercore.library")
}

description = "Internal helpers shared by the ServerCore modules."

dependencies {
    api(project(":servercore-api"))
    api(libs.slf4j.api)
    implementation(libs.gson)
}
