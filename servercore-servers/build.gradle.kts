plugins {
    id("servercore.library")
}

description = "Server registry, heartbeats, discovery and maintenance mode."

dependencies {
    api(project(":servercore-messaging"))
}
