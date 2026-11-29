pluginManagement {
    repositories {
        google()
        // Googles Spiegel von Maven Central (Maven Central selbst drosselt hier mit HTTP 429)
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        maven { url = uri("https://repo1.maven.org/maven2") }
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Googles Spiegel von Maven Central (Maven Central selbst drosselt hier mit HTTP 429)
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        maven { url = uri("https://repo1.maven.org/maven2") }
    }
}
rootProject.name = "Sprachnotizen"
include(":app")
