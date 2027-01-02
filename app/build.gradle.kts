import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.kover)
}

val selkieVersion = "0.1.0-mvp.1"
// The release workflow passes the tag's version as -Pselkie.version; every other build keeps selkieVersion.
val appVersion = (findProperty("selkie.version") as String?) ?: selkieVersion
// major * 1,000,000 + minor * 1,000 + patch, so each release installs over the one before. selkieVersion is 1.
val appVersionCode = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(appVersion)?.destructured
    ?.let { (major, minor, patch) -> major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt() } ?: 1
// CI passes the commit as -Pselkie.buildMetadata, so a rolling build's version name says which commit it
// is (0.1.0-mvp.1+g455770d). It is SemVer build metadata: versionCode ignores it.
val buildMetadata = (findProperty("selkie.buildMetadata") as String?)?.takeIf { it.isNotBlank() }
val appVersionName = if (buildMetadata != null) "$appVersion+$buildMetadata" else appVersion
val selkieCommit = System.getenv("GITHUB_SHA")?.takeIf { it.matches(Regex("[0-9a-fA-F]{7,64}")) }?.take(7)
    ?: runCatching {
        providers.exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim().takeIf { it.matches(Regex("[0-9a-fA-F]{4,64}")) }
    }.getOrNull()
    ?: "unknown"
fun buildConfigString(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "\\n").replace("\r", "\\r") + "\""
// A private release key that only the release workflow has (from the GitHub environment `release`).
// Without it, release builds keep the public MVP test key in keystore/, as debug and CI builds always do.
val releaseKeystore: String? = System.getenv("SELKIE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
// A build that is one Linux app (one-app/README.md): -Pselkie.oneApp=<its properties file>, and
// -Pselkie.oneApp.image=<directory>, whose image/ is the Linux system it brings, as an OCI image layout for
// the one ABI that -Pselkie.oneApp.abi names.
val oneApp = (findProperty("selkie.oneApp") as String?)?.let { path ->
    Properties().apply { rootProject.file(path).inputStream().use { load(it) } }
}
val oneAppImage = oneApp?.let { rootProject.file(property("selkie.oneApp.image") as String) }
/** The digest that image is installed by. Anything in the APK is as good as the APK, so the app trusts it. */
val carriedImage = oneAppImage?.let { dir: File ->
    val index = groovy.json.JsonSlurper().parse(dir.resolve("image/index.json")) as Map<*, *>
    ((index["manifests"] as List<*>).single() as Map<*, *>)["digest"] as String
}.orEmpty()
val abis = oneApp?.let { listOf(property("selkie.oneApp.abi") as String) } ?: listOf("arm64-v8a", "x86_64")
val nativeLibs = listOf(
    "libdroidc.so", "libdroidc-guest.so", "libcgshim.so", "libifshim.so", "libusbshim.so", "libproot.so", "libproot-loader.so",
    // native/selkie-compositor (cargo ndk), the in-app Wayland compositor.
    "libselkie_compositor.so",
)

// Staged when the engine build has them and left out otherwise: droidc's udmabuf shim (crates/bufshim),
// Flatpak identity shim (crates/procshim) and OpenXR runtime (crates/xrshim) are newer than some pinned engines, and Selkie uses each only when it is
// there. The same for the GPU render server (third_party/virglrenderer), which a local build may not have built.
// proot's loader for 32-bit programs exists for x86_64 only.
val optionalNativeLibs = listOf("libbufshim.so", "libprocshim.so", "libxrshim.so",
    // No library: the portal frontend for images without one, packed (droidc's bundles/portal).
    "libportal.so", "libproot-loader32.so", "libvirgl_test_server.so", "libvirgl_render_server.so",
    // droidc's direct launcher and its hook, in engines from droidc's crates/droidc-launch on (64-bit only).
    "libdroidc-launch.so", "libguesthook.so")

// Native binaries are not committed. They are copied into src/main/jniLibs/<abi>/ from
//   -Pselkie.nativeBinDir=<dir>   (layout <dir>/<abi>/lib*.so)   or   third_party/bin/<abi>/
// -Pselkie.allowMissingNative=true lets a local compile check proceed without them.
val nativeBinDir: File = (findProperty("selkie.nativeBinDir") as String?)?.let { file(it) }
    ?: rootProject.file("third_party/bin")
val droidcRevision = providers.fileContents(layout.file(providers.provider { File(nativeBinDir, "DROIDC_COMMIT") }))
    .asText.orNull?.trim()?.takeIf { it.matches(Regex("[0-9a-f]{40}")) }
val droidcRef = droidcRevision?.take(7) ?: "unknown"
// The release version of the bundled engine, from droidc's signed release index for the same revision (CI
// writes it). Empty when droidc never released that revision or in a local build: engine updates then
// fail closed, because a downloaded engine cannot be shown to be newer than the bundled one.
val droidcVersion = providers.fileContents(layout.file(providers.provider { File(nativeBinDir, "DROIDC_VERSION") }))
    .asText.orNull?.trim()?.takeIf { it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) }.orEmpty()
val droidcDigest = providers.fileContents(rootProject.layout.projectDirectory.file("droidc.digest"))
    .asText.get().trim().also { require(it.matches(Regex("sha256:[0-9a-f]{64}"))) { "droidc.digest is not a sha256 digest" } }
// The watch remote talks to the watch over the Wear Data Layer, which needs Google Play services.
// -Pselkie.wear=false builds without them (F-Droid and the like): the remote is left out, the rest is the same.
val wearRemote = (findProperty("selkie.wear") as String?) != "false"
// Play builds must never download executable engine updates.
val playBuild = (findProperty("selkie.playBuild") as String?) == "true"
val allowMissingNative = (findProperty("selkie.allowMissingNative") as String?) == "true"
val jniLibsOut = layout.projectDirectory.dir("src/main/jniLibs")

val stageNativeLibs by tasks.registering {
    group = "selkie"
    description = "Copies libdroidc.so/libproot.so/libproot-loader.so into jniLibs (fails if missing)."
    inputs.property("dir", nativeBinDir.path)
    inputs.files(abis.flatMap { abi -> (nativeLibs + optionalNativeLibs).map { lib -> File(nativeBinDir, "$abi/$lib") } })
    inputs.property("allowMissing", allowMissingNative)
    outputs.dir(jniLibsOut)
    doLast {
        val missing = mutableListOf<String>()
        for (abi in abis) for (lib in nativeLibs) {
            val src = File(nativeBinDir, "$abi/$lib")
            val dst = jniLibsOut.file("$abi/$lib").asFile
            if (src.isFile) {
                dst.parentFile.mkdirs()
                src.copyTo(dst, overwrite = true)
            } else if (!dst.isFile) {
                missing += src.path
            }
        }
        for (abi in abis) for (lib in optionalNativeLibs) {
            val src = File(nativeBinDir, "$abi/$lib")
            val dst = jniLibsOut.file("$abi/$lib").asFile
            if (src.isFile) {
                dst.parentFile.mkdirs()
                src.copyTo(dst, overwrite = true)
            } else {
                // Not one from an earlier build with another engine.
                dst.delete()
            }
        }
        if (missing.isNotEmpty()) {
            val msg = "Missing native binaries:\n  " + missing.joinToString("\n  ") +
                "\nBuild droidc and proot (see README) and pass -Pselkie.nativeBinDir=<dir> " +
                "(layout <dir>/<abi>/lib*.so), or use -Pselkie.allowMissingNative=true for a compile-only build."
            if (allowMissingNative) logger.warn("WARNING: $msg") else throw GradleException(msg)
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(stageNativeLibs) }

android {
    namespace = "io.github.keplersj.selkie"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }
    // Android Automotive's driving state; the library is on the car's system image, not in the APK.
    useLibrary("android.car")

    defaultConfig {
        applicationId = oneApp?.getProperty("applicationId") ?: "io.github.keplersj.selkie"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += abis }
        buildConfigField("String", "SELKIE_COMMIT", buildConfigString(selkieCommit))
        buildConfigField("String", "DROIDC_REF", buildConfigString(droidcRef))
        buildConfigField("boolean", "ENGINE_UPDATES", (!playBuild).toString())
        buildConfigField("String", "CARRIED_IMAGE", buildConfigString(carriedImage))
        buildConfigField("String", "BUNDLED_ENGINE_DIGEST", buildConfigString(droidcDigest))
        buildConfigField("String", "BUNDLED_ENGINE_REVISION", buildConfigString(droidcRevision.orEmpty()))
        buildConfigField("String", "BUNDLED_ENGINE_VERSION", buildConfigString(droidcVersion))
        buildConfigField("String", "PROOT_SOURCE_URL",
            "\"https://github.com/keplersj/Selkie/releases/tag/v$appVersion\"")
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
        release {
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "mvp")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets.getByName("main").kotlin.srcDir("src/main/kotlin")
    // What the phone and the watch say to each other, shared with :wear.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/watch/kotlin"))
    // The engine's client and the guest's command line, shared with :wear, which runs containers too.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/engine/kotlin"))
    // The binding to Selkie's compositor, shared with :wear: a watch shows a graphical session too.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/display/kotlin"))
    sourceSets.getByName("main").kotlin.srcDir(if (wearRemote) "src/wear/kotlin" else "src/nowear/kotlin")
    if (oneApp != null) {
        val own = rootProject.file("one-app/app")
        defaultConfig {
            manifestPlaceholders["oneAppLabel"] = oneApp.getProperty("label")
            for (key in listOf("url", "sha256"))
                buildConfigField("String", "ONE_APP_${key.uppercase()}", buildConfigString(oneApp.getProperty("appimage.${abis.single()}.$key")))
        }
        sourceSets.getByName("main").kotlin.srcDir(File(own, "kotlin"))
        sourceSets.getByName("main").assets.srcDir(oneAppImage!!)
        // The image is compressed already, and too big to go through the packager's memory twice.
        androidResources.noCompress += ""
        for (type in listOf("debug", "release")) sourceSets.getByName(type).manifest.srcFile(File(own, "AndroidManifest.xml"))
    }
    // Helpers for both unit and device tests.
    sourceSets.getByName("test").kotlin.srcDir("src/sharedTest/kotlin")
    sourceSets.getByName("androidTest").kotlin.srcDir("src/sharedTest/kotlin")
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperties["robolectric.pixelCopyRenderMode"] = "hardware"
            it.maxHeapSize = "4096m"
        }
    }
}

// Every @Preview in ui/ becomes a Robolectric screenshot test (see docs/ui-previews.md).
//   ./gradlew recordRoborazziDebug    writes PNGs to app/screenshots/
//   ./gradlew compareRoborazziDebug   writes diffs against them to build/outputs/roborazzi/
roborazzi {
    outputDir.set(layout.projectDirectory.dir("screenshots"))
    compare { outputDir.set(layout.buildDirectory.dir("outputs/roborazzi")) }
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    generateComposePreviewRobolectricTests {
        enable = true
        packages = listOf("io.github.keplersj.selkie.ui")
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

// Mutation testing of the unit tests (PIT), which the nightly workflow runs:
//   ./gradlew -Pselkie.pitest=true -Pselkie.allowMissingNative=true :app:pitestDebug
// Applied only with that property, so ordinary builds don't configure it.
if ((findProperty("selkie.pitest") as String?) == "true") {
    apply(plugin = "pl.droidsonroids.pitest")
    extensions.configure<pl.droidsonroids.gradle.pitest.PitestPluginExtension> {
        targetClasses.set(setOf("io.github.keplersj.selkie.*"))
        excludedClasses.set(setOf("*.BuildConfig", "*.ComposableSingletons*", "*.R", "*.R$*"))
        // Roborazzi's screenshot tests check pixels, not logic, and are slow under PIT.
        excludedTestClasses.set(setOf("*Roborazzi*", "*Screenshot*"))
        threads.set(4)
        // PIT starts its own test JVMs, without what the Android plugin gives the unit test tasks:
        // Robolectric needs java.io open to close a ParcelFileDescriptor.
        jvmArgs.set(listOf("--add-opens=java.base/java.io=ALL-UNNAMED"))
        outputFormats.set(setOf("XML", "HTML"))
        timestampedReports.set(false)
        timeoutConstInMillis.set(10_000)
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // The portals' Android side: the picker, printing, the camera, screen sharing and their questions.
    implementation(project(":portal"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.window)
    // App icons from a container's icon theme are often SVG.
    implementation(libs.androidsvg)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.termux.terminal.view)
    implementation(libs.termux.terminal.emulator)
    implementation(libs.xr.compose)
    implementation(libs.xr.runtime)
    implementation(libs.xr.arcore)
    implementation(libs.xr.scenecore)
    if (wearRemote) {
        implementation(libs.play.services.wearable)
        implementation(libs.androidx.fragment)
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.preview.scanner.support)
    testImplementation(libs.composable.preview.scanner)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.compose.ui.test.manifest)
}
