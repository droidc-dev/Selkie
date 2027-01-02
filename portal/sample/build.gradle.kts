// An app of its own around the portal library: what an APK that carries one Linux app does with it, with
// none of Selkie's code. Its "Linux app" is a shell script that speaks host-link's lines. Never released.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.droidc.portal.sample"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }

    defaultConfig {
        applicationId = "dev.droidc.portal.sample"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":portal"))

    // The library keeps to itself what its activities are made of, and the test opens one.
    testImplementation(libs.androidx.activity)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
