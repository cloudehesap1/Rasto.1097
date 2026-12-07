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
        // NewPipe Extractor (YouTube ses akışı, anahtarsız)
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "RASTO"
include(":app")
