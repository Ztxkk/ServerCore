plugins {
    id("servercore.library")
}

description = "Contract between the core and a platform, plus the parts that all platforms share."

dependencies {
    api(project(":servercore-common"))
}
