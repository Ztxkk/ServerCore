plugins {
    id("servercore.library")
}

description = "Helpers for plugin developers: thread hand-over and an in-memory ServerCore for unit tests."

dependencies {
    api(project(":servercore-api"))
    implementation(project(":servercore-events"))
    implementation(project(":servercore-platform"))
}
