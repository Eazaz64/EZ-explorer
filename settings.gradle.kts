pluginManagement {
    repositories {
        google()
        // Google's copy of Maven Central comes first, because Maven Central sometimes blocks GitHub (error 429).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's copy of Maven Central comes first, because Maven Central sometimes blocks GitHub (error 429).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // Only for the 7-Zip engine
        maven("https://jitpack.io") { content { includeGroup("com.github.omicronapps") } }
    }
}
rootProject.name = "EZExplorer"
include(":app")
