pluginManagement {
    repositories {
        // Route Kotlin plugin markers and artifacts to Central, not the Android repository.
        exclusiveContent {
            forRepository { mavenCentral() }
            filter { includeGroupByRegex("org[.]jetbrains[.]kotlin([.].*)?") }
        }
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
rootProject.name = "de-doom"
include(":app")
