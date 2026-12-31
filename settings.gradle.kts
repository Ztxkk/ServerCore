rootProject.name = "servercore"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/") {
            content {
                includeGroup("io.papermc.paper")
                includeGroup("dev.folia")
                includeGroupAndSubgroups("com.velocitypowered")
                includeGroup("com.mojang")
                includeGroup("net.md-5")
            }
        }
    }
}

// Libraries, in dependency order.
include("servercore-api")
include("servercore-common")
include("servercore-messaging")
include("servercore-storage")
include("servercore-events")
include("servercore-servers")
include("servercore-players")
include("servercore-platform")
include("servercore-core")
include("servercore-sdk")

// Platform adapters and deployable artifacts.
include("servercore-proxy")
include("servercore-paper")
include("servercore-folia")
include("servercore-paper-plugin")
include("servercore-admin")

// Not published.
include("servercore-examples")
include("servercore-integration-tests")
include("servercore-platform-tests")
include("servercore-benchmarks")
