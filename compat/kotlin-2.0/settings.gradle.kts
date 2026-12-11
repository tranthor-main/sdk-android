// An app on the oldest Kotlin the libraries support, compiled against them as published (scripts/test-kotlin-compat.sh).
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("sdkRepo").get()) }
        google()
        mavenCentral()
    }
}
rootProject.name = "kotlin-2.0-app"
include(":app")
