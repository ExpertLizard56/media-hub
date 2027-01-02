pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "media-hub"
include(":tv")
include(":music")
// The shared code both apps are built on, in shared/ (shared/platform.md).
include(":hubclient", ":platform-ui", ":platform-player")
project(":hubclient").projectDir = file("shared/hubclient")
project(":platform-ui").projectDir = file("shared/platform-ui")
project(":platform-player").projectDir = file("shared/platform-player")
