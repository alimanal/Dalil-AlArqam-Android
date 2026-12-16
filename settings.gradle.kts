pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        // KSP is published to Maven Central, not Google's Android Maven repository.
        excludeGroup("com.google.devtools.ksp")
        includeGroupByRegex("androidx.*")
      }
    }
    // Use the same Maven Central mirror for Kotlin plugin markers to avoid
    // transient Plugin Portal / Maven Central resolution failures in CI.
    maven {
      url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
      content {
        includeGroupByRegex("org\\.jetbrains\\.kotlin(\\..*)?")
        includeGroup("com.google.devtools.ksp")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}


dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    // Google-hosted Maven Central mirror avoids transient Maven Central HTTP 429 throttling in CI.
    maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
    mavenCentral()
  }
}

rootProject.name = "DaleelAlArqam"

include(":app")
