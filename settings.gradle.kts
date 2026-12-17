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

rootProject.name = "RoadCopilot"

include(
    ":app",
    ":core",
    ":core:geo",
    ":core:database",
    ":core:network",
    ":core:location",
    ":core:audio",
    ":core:vehicle",
    ":navigation",
    ":routing",
    ":road-analysis",
    ":curve-analysis",
    ":hazard-analysis",
    ":driving-copilot",
    ":driving-profile",
    ":gear-advisor",
    ":tts",
    ":obd",
    ":telemetry",
    ":vehicle-health",
    ":trip-analytics",
    ":offline-maps",
    ":offline-router",
    ":android-auto",
    ":settings",
    ":design-system",
    ":intelligence",
)
