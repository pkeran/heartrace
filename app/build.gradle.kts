plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.freebudsfinder"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.freebudsfinder"
        minSdk = 26
        // Retain the native activity's inset behavior on Android 15 in this sideload build.
        targetSdk = 34
        versionCode = 3
        versionName = "0.2.1"
        buildConfigField("String", "GITHUB_RELEASE_REPO", "\"pkeran/freebuds-finder\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core:1.15.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
