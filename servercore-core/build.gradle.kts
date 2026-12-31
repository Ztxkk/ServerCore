plugins {
    id("servercore.library")
}

description = "Wires all services into a running ServerCore instance."

dependencies {
    api(project(":servercore-messaging"))
    api(project(":servercore-storage"))
    api(project(":servercore-events"))
    api(project(":servercore-servers"))
    api(project(":servercore-players"))
    api(project(":servercore-platform"))
}
