// The Android half of droidc's portals (xdg-desktop-portal-droidc): what a Linux app asks for through
// `droidc host-link`, answered with Android's own picker, print screen, permissions and capture. Selkie uses
// it, and so can an APK that carries one Linux app; nothing here knows Selkie. See portal/README.md.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kover)
}

android {
    namespace = "dev.droidc.portal"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }

    defaultConfig { minSdk = 29 }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // The activities that wait for Android's own screens (the picker, the screen-sharing question).
    implementation(libs.androidx.activity)
    // The lines are JSON objects, and the host hands them over parsed.
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
