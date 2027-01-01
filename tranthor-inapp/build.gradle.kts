plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.maven.publish)
}

description = "Tranthor in-app messages and content cards for Android."

android {
    namespace = "com.tranthor.inapp"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        minSdk = 23
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("test").kotlin.directories.add(rootProject.file("test-support/kotlin").path)
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.maxHeapSize = "1g"
            test.testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
            // Screenshot comparisons are pixel exact only on the OS they were recorded on, so they are opt-in.
            listOf("tranthor.screenshots").forEach { key -> project.findProperty(key)?.let { test.systemProperty(key, it) } }
        }
    }

    lint {
        abortOnError = true
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        optIn.add("com.tranthor.sdk.InternalTranthorApi")
    }
}

dependencies {
    // TranthorInApp is created from the core's TranthorSDK and its updates are a StateFlow.
    api(project(":tranthor-sdk"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.process)
    // OnBackPressedDispatcher.
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    // The real web view of an HTML message; run on an emulator or device.
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
