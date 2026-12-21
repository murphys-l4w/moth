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
        // Termux terminal-emulator / terminal-view (see app/build.gradle.kts)
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "Moth"
include(":app")
