plugins {
    id("servercore.library")
}

description = "Player profiles, sessions, synchronized data and statistics."

dependencies {
    api(project(":servercore-messaging"))
}
