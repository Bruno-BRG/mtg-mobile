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
        // Forge (forge-core, forge-game, forge-ai, forge-gui) is installed here by `mvn install` in ../mtg/forge.
        mavenLocal {
            content { includeGroup("forge") }
        }
    }
}

rootProject.name = "manaforge-mobile"

include(":engine-port", ":core", ":app")
