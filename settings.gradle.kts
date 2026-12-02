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

rootProject.name = "UniversalCGM"

include(
    ":app",
    ":core:model",
    ":core:database",
    ":core:charts",
    ":core:export",
    ":core:ui",
    ":drivers:api",
    ":drivers:libre2-diagnostics",
    ":drivers:libre2-ble",
    ":drivers:libre2-abbott",
    ":drivers:ottai-stub",
    ":drivers:demo",
    ":features:sensorlab",
    ":features:readings",
    ":features:dashboard",
    ":features:settings",
)
include(":features:health")
