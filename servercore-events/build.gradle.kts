plugins {
    id("servercore.library")
}

description = "Local event bus and distributed events on top of the messaging API."

dependencies {
    api(project(":servercore-common"))
}
