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

rootProject.name = "TollWisePH"

// Pure-JVM module shared by the app and the PC tools: routing profiles and toll calculation.
include(":core")
// PC-side tool that turns the OSM extract into the GraphHopper graph shipped to the phone.
include(":graph-builder")
project(":graph-builder").projectDir = file("tools/graph-builder")
// The Android app. Needs the Android SDK, which is set up by env.ps1 and .devenv.
include(":app")
