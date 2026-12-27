// Selkie's watch remote for Wear OS. It shares the phone app's applicationId and signing key, which the
// Wear Data Layer needs before the two apps will talk to each other.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.kover)
}

// Same version and release key as the phone app (see app/build.gradle.kts): the Data Layer needs matching signatures.
val appVersion = (findProperty("selkie.version") as String?) ?: "0.1.0-mvp.1"
val appVersionCode = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(appVersion)?.destructured
    ?.let { (major, minor, patch) -> major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt() } ?: 1
// CI passes the commit as -Pselkie.buildMetadata, so a rolling build's version name says which commit it
// is (0.1.0-mvp.1+g455770d). It is SemVer build metadata: versionCode ignores it.
val buildMetadata = (findProperty("selkie.buildMetadata") as String?)?.takeIf { it.isNotBlank() }
val appVersionName = if (buildMetadata != null) "$appVersion+$buildMetadata" else appVersion
val releaseKeystore: String? = System.getenv("SELKIE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }

// The engine, for containers on the watch itself: the same binaries the phone app bundles (see
// app/build.gradle.kts for where they come from), and their 32-bit ARM build, which only the watch has:
// most watches run 32-bit programs. They are copied when they are at hand and never required: without
// them the watch app is the remote it always was.
val engineAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val engineLibs = listOf("libdroidc.so", "libdroidc-guest.so", "libcgshim.so", "libifshim.so", "libusbshim.so",
    "libproot.so", "libproot-loader.so")
// Selkie's compositor (native/selkie-compositor), for an image with a screen of its own. Without it
// the watch's container is a terminal.
val compositorLib = "libselkie_compositor.so"
val nativeBinDir: File = (findProperty("selkie.nativeBinDir") as String?)?.let { file(it) }
    ?: rootProject.file("third_party/bin")
val jniLibsOut = layout.projectDirectory.dir("src/main/jniLibs")
val stageEngine by tasks.registering {
    group = "selkie"
    description = "Copies the engine's binaries into the watch app's jniLibs when they are present."
    inputs.property("dir", nativeBinDir.path)
    inputs.files(engineAbis.flatMap { abi -> (engineLibs + compositorLib).map { lib -> File(nativeBinDir, "$abi/$lib") } })
    outputs.dir(jniLibsOut)
    doLast {
        for (abi in engineAbis) {
            val sources = engineLibs.map { File(nativeBinDir, "$abi/$it") }
            // All of an ABI's files or none: half an engine can't run anything.
            if (sources.all { it.isFile }) for (src in sources + listOfNotNull(File(nativeBinDir, "$abi/$compositorLib").takeIf { it.isFile })) {
                src.copyTo(jniLibsOut.file("$abi/${src.name}").asFile.also { it.parentFile.mkdirs() }, overwrite = true)
            }
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(stageEngine) }

android {
    namespace = "io.github.keplersj.selkie.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.keplersj.selkie"
        minSdk = 30
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("mvp") {
            storeFile = rootProject.file("keystore/selkie-mvp.jks")
            storePassword = "selkie-mvp-insecure"
            keyAlias = "selkie-mvp"
            keyPassword = "selkie-mvp-insecure"
        }
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("SELKIE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SELKIE_KEY_ALIAS")
                keyPassword = System.getenv("SELKIE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("mvp") }
        release { signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "mvp") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    // The engine's binaries are run from the app's native library directory, so they must be unpacked there.
    packaging { jniLibs { useLegacyPackaging = true } }
    sourceSets.getByName("main").kotlin.srcDir("src/main/kotlin")
    // What the phone and the watch say to each other, shared with :app.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/watch/kotlin"))
    // The engine's client and the guest's command line, shared with :app: the watch runs containers too.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/engine/kotlin"))
    // The binding to Selkie's compositor, shared with :app: a watch shows a graphical session too.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/display/kotlin"))
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperties["robolectric.pixelCopyRenderMode"] = "hardware"
            it.maxHeapSize = "4096m"
            // Full causes in the log: CI's test reports can't be read from everywhere.
            it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
        }
    }
}

// Every @Preview in the wear package becomes a Robolectric screenshot test, as in :app.
roborazzi {
    outputDir.set(layout.projectDirectory.dir("screenshots"))
    compare { outputDir.set(layout.buildDirectory.dir("outputs/roborazzi")) }
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    generateComposePreviewRobolectricTests {
        enable = true
        packages = listOf("io.github.keplersj.selkie.wear")
        robolectricConfig = mapOf("sdk" to "[35]")
    }
}

// Line coverage of the unit tests: ./gradlew koverHtmlReportRelease (CI's "Coverage" step reports it).
// @Preview functions only exist to be drawn by the screenshot tests, so they don't count.
kover {
    reports {
        filters {
            excludes {
                annotatedBy("androidx.compose.ui.tooling.preview.Preview")
                classes("*.BuildConfig", "*.ComposableSingletons*")
            }
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.play.services.wearable)
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    // Tiles hand back a ListenableFuture. Named here because the debug-only renderer brings
    // all of Guava, which turns the listenablefuture stub on the compile classpath empty.
    implementation(libs.guava)
    implementation(libs.wear.remote.interactions)
    implementation(libs.androidx.concurrent.futures)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // The terminal of a container on the watch itself, as in :app.
    implementation(libs.termux.terminal.view)
    implementation(libs.termux.terminal.emulator)

    testImplementation(libs.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.preview.scanner.support)
    testImplementation(libs.composable.preview.scanner)
    // Draws the tile the way a watch does, for its screenshot (src/testDebug). A test-only
    // dependency's resources never reach the test R jar, so it rides on the debug build.
    debugImplementation(libs.wear.tiles.renderer)
    debugImplementation(libs.compose.ui.test.manifest)
}
