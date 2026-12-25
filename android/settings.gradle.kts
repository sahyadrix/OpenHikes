pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = java.net.URI("https://maplibre.org/maplibre-native/android") }
    }
}

rootProject.name = "OpenHikes"

include(":app")
include(":core:model")
include(":core:gpx")
include(":core:rust-core")
include(":core:database")
include(":core:location")
include(":core:designsystem")
include(":feature:map")
include(":feature:library")
include(":feature:recorder")
include(":feature:details")
