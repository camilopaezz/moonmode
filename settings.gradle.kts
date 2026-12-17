pluginManagement {
    repositories {
        google()
        // Google's Maven Central mirror: Maven Central rate-limits GitHub runners (HTTP 429) on cold caches.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.9.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's Maven Central mirror: Maven Central rate-limits GitHub runners (HTTP 429) on cold caches.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "st2-mode"
include(":app")
