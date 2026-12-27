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
    // Route all Maven Central plugin markers and transitive buildscript artifacts
    // through the Google-hosted mirror before the rate-limited public endpoint.
    // This must remain unrestricted: AGP/KSP plugin classpaths also need third-party
    // groups such as com.squareup, org.ow2.asm, org.jetbrains and com.google.protobuf.
    maven {
      url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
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
    // POI Android is published through JitPack and shades Apache POI 3.17 for Android.
    maven { url = uri("https://jitpack.io") }
    mavenCentral()
  }
}

rootProject.name = "DaleelAlArqam"

include(":app")
