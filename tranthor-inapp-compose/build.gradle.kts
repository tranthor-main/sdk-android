plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.maven.publish)
}

description = "Jetpack Compose content cards for Tranthor in-app."

android {
    namespace = "com.tranthor.inapp.compose"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        minSdk = 23
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
    }
}

kotlin {
    explicitApi()
}

dependencies {
    api(project(":tranthor-inapp"))
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    // ContentCardList takes foundation's PaddingValues.
    api(libs.compose.foundation)
}
