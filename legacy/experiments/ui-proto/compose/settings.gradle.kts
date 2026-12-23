// Standalone-проект прототипа (CONTRACT §1): вне корневого settings.gradle.kts.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // FAIL_ON_PROJECT_REPOS: плагин Node с distBaseUrl=null не добавляет
    // project-репозиторий; дистрибутив Node — из settings (образец корня).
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

rootProject.name = "ui-proto-compose"