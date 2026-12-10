rootProject.name = "Dashline"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":app")
// Test-only: libjpeg-turbo (TurboJPEG) built from source, for the on-device encoder benchmark.
include(":turbojpeg")
