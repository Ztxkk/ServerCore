plugins {
    id("servercore.library")
}

description = "Paper adapter. Also the base of the Folia adapter."

dependencies {
    // Not visible to plugins that compile against this module; they only need the API.
    api(project(":servercore-api"))
    implementation(project(":servercore-core"))
    compileOnly(libs.paper.api)
}
