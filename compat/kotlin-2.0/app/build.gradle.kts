plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.consumer"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    defaultConfig { minSdk = 23 }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val sdkVersion = providers.gradleProperty("sdkVersion").get()
dependencies {
    implementation("com.tranthor:tranthor-sdk:$sdkVersion")
    implementation("com.tranthor:tranthor-push:$sdkVersion")
    implementation("com.tranthor:tranthor-inapp-compose:$sdkVersion")
}
