pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central (avoids Central's rate limiting); Central itself as fallback.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central (avoids Central's rate limiting); Central itself as fallback.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // Offline speech recognition (Zapline Books): published as a file on its GitHub releases, not in Maven.
        ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download") {
            patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeModule("k2-fsa", "sherpa-onnx") }
        }
    }
}
rootProject.name = "Zapline"
include(":app", ":core", ":desktop", ":books")
