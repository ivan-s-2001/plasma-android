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
        ivy {
            name = "Node.js"
            url = uri("https://nodejs.org/dist/")
            patternLayout { artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]") }
            metadataSources { artifact() }
            content { includeModule("org.nodejs", "node") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "plasma-tv"

include(":app-tv")
include(":core:model")
include(":core:network")
include(":engine:torrserver")
include(":engine:embedded")
include(":providers:torrent-search:jackett")
include(":providers:torrent-search:jacred")
include(":providers:catalog:tmdb")

include(":ui:design")

include(":core:sync")
include(":core:torrent-search")
include(":core:catalog")
include(":providers:sync:object-store")
include(":providers:sync:google-drive")
include(":providers:sync:onedrive")
include(":providers:sync:yandex-disk")
include(":providers:sync:cursor-test")
include(":remote:server")

include(":providers:sync:plasma-sync")
