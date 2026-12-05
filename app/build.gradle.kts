import java.io.File
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing secrets never live in this file. They come from
// keystore.properties at the repo root (git-ignored; see
// keystore.properties.example) or, for CI, from environment variables.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    keystoreProps.getProperty(key)?.takeIf { it.isNotBlank() } ?: System.getenv(env)?.takeIf { it.isNotBlank() }

// IDUCar Android Auto PROJECTION (T1): the projection entry points come from
// the unpublished 2019 `aauto.aar`. It only exists on the owner's machine
// (local-libs/ is git-ignored and must never be committed), so a normal
// checkout builds exactly as before, without the projection source set.
val iducarAautoAar = rootProject.file("local-libs/aauto.aar")
val iducarProjectionEnabled = iducarAautoAar.exists()

android {
    namespace = "com.idupi.app"
    compileSdk {
        // Filament 1.81.0 (A5 3D car) publishes AAR metadata requiring API 37.
        version = release(37) {
            minorApiLevel = 0
        }
    }

    defaultConfig {
        applicationId = "com.idupi.app"
        minSdk = 29
        targetSdk = 36
        // Owner-visible update marker: every shipped build bumps both, so
        // "which APK am I running" is answerable from the system settings.
        // Same-versionCode installs get silently skipped by some phone
        // installers -- that is how a stale build masqueraded as the new one.
        versionCode = 144
        versionName = "2.43"

        // IDUCar projection (T1): the manifest keeps one service entry whose
        // android:enabled value follows this placeholder. Without the optional
        // aauto.aar the service stays disabled and no projection class is
        // compiled into the APK.
        manifestPlaceholders["iducarProjectionEnabled"] = iducarProjectionEnabled.toString()
        buildConfigField("boolean", "IDUCAR_PROJECTION", iducarProjectionEnabled.toString())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // A5/S2: Filament ships armeabi-v7a/arm64-v8a/x86/x86_64. The
            // owner's phone is arm64 and the DHU is x86_64; keeping only those
            // two cuts ~10 MB from the APK. Everything else still builds for
            // the same two ABIs.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    sourceSets {
        // AGP 9 built-in Kotlin compiles the `kotlin` source directories; a
        // srcDir on `java` alone would leave the projection .kt files out.
        getByName("main") {
            if (iducarProjectionEnabled) {
                kotlin.srcDir("src/projection/java")
            }
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file(signingValue("storeFile", "IDUPI_KEYSTORE_FILE") ?: "idupi-release.keystore")
            storePassword = signingValue("storePassword", "IDUPI_KEYSTORE_PASSWORD")
            keyAlias = signingValue("keyAlias", "IDUPI_KEY_ALIAS") ?: "idupi"
            keyPassword = signingValue("keyPassword", "IDUPI_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures {
        compose = true
        // BuildConfig.VERSION_NAME is the UI's "which build am I running"
        // marker (Settings + nav drawer); AGP stops generating the class by
        // default unless this flag is on.
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    testOptions {
        unitTests {
            // android.util.Log isn't mocked on the plain JVM test classpath (no Robolectric);
            // this makes calls like Log.w(...) return defaults instead of throwing.
            isReturnDefaultValues = true
        }
    }
    packaging {
        jniLibs {
            // Filament, gltfio and the bundled aauto AAR each ship libc++_shared.
            pickFirsts += "**/libc++_shared.so"
        }
    }
}

// Phone shell (phone-shell T3b): the helper APK shipped inside IDUPI's assets.
// The helper is release-signed; a debug IDUPI build does not share that
// signature. That is fine here: adb (shell) installs the helper, and the
// signature-protected Binder that will care about the match arrives in T4.
val copyShellHelperApk = tasks.register<CopyShellHelperApkTask>("copyShellHelperApk") {
    dependsOn(":shellhelper:assembleRelease")
    helperApk.set(
        project(":shellhelper").layout.buildDirectory.file(
            "outputs/apk/release/shellhelper-release.apk"
        )
    )
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            copyShellHelperApk,
            CopyShellHelperApkTask::outputDir
        )
    }
}

// Filament 1.81.0's POM pulls kotlin-stdlib 2.4.0, which this project's Kotlin
// compiler (metadata 2.2) cannot read. Filament core/gltfio are Java; pin the
// stdlib to the compiler's own line instead of upgrading the whole toolchain.
configurations.configureEach {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-stdlib:2.2.10")
        force("org.jetbrains.kotlin:kotlin-stdlib-common:2.2.10")
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    
    // Jetpack Compose
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.compose.ui:ui:1.6.1")
    implementation("androidx.compose.ui:ui-graphics:1.6.1")
    implementation("androidx.compose.ui:ui-tooling-preview:1.6.1")
    implementation("androidx.compose.material3:material3:1.2.0")
    implementation("androidx.compose.material:material-icons-extended:1.6.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")

    // Ktor Client & WebSockets
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.websockets)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)

    // DataStore-backed settings persistence (PR 3 / Task 4.2).
    implementation(libs.androidx.datastore.preferences)

    // Phone guardian (phone-guardian T2): a 6 h periodic pass and the
    // throttled screen-off run survive process death and reboot via WorkManager.
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // LAN devices (lan-devices T1): the LG webOS SSAP driver needs a WebSocket
    // client that can trust the TV's self-signed certificate on its LAN host.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Accounts hub (T8): Xiaomi's own login page runs in an in-app WebView, and
    // the Google handoff opens the QR login link in a Custom Tab so the
    // browser's Google session works (WebViews get `disallowed_useragent`).
    implementation("androidx.browser:browser:1.8.0")

    // Health Connect (phone-health T2): the phone reads steps, heart rate,
    // sleep and friends from the platform store. Pinned to the last stable
    // release; alpha/beta builds are not a base for a health data reader.
    implementation(libs.androidx.health.connect.client)

    // On-device offline AI summaries (Phase 2):
    // Tier 1: Google AICore / Gemini Nano on whitelisted Pixel/S25 handsets.
    // Tier 2: Google LiteRT-LM (GPU/CPU) for all 64-bit >=6GB RAM handsets (e.g. S24 Ultra).
    implementation(libs.mlkit.genai.prompt)
    implementation(libs.litertlm.android)

    // Phase 3: Native Android Auto (sideload-compatible MediaBrowserService +
    // CarConnection projection detection + Car MessagingStyle voice replies).
    implementation(libs.androidx.media)
    implementation(libs.androidx.car.app)

    // IDUCar A5 3D car (S2): raw Filament + gltfio, Apache-2.0. The model
    // itself is imported at runtime by the owner and never bundled.
    // filament-utils-android 1.81.0 is compiled with Kotlin 2.4 metadata, which
    // this project's Kotlin 2.0.21 compiler cannot read; the few helpers we
    // need (display info, surface lifecycle, camera framing) are implemented
    // directly on the render thread instead.
    implementation("com.google.android.filament:filament-android:1.81.0")
    implementation("com.google.android.filament:gltfio-android:1.81.0")

    // IDUCar Android Auto PROJECTION (T1): opt-in only. The unpublished
    // aauto.aar provides CarActivityService/CarActivity; it is git-ignored, so
    // an ordinary checkout has neither the dependency nor the source set.
    if (iducarProjectionEnabled) {
        implementation(files(iducarAautoAar))
    }

    // In-app adb client (phone-shell T2): pairing + `shell:` over the phone's
    // own Wireless debugging. Dual licensed GPL-3.0-or-later OR Apache-2.0;
    // used here under Apache-2.0. Conscrypt provides the TLS 1.3 stack the
    // pairing protocol needs; bcpkix builds our self-signed adb client cert.
    implementation(libs.libadb.android)
    implementation(libs.conscrypt.android)
    implementation(libs.bouncycastle.bcpkix)
    implementation(libs.bouncycastle.bcprov)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    // Device-matrix smoke test (T2): Compose semantics drive the drawer and
    // UiAutomator gets the device for screenshots; the manifest artifact lets
    // the test activity share the app process.
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.6.1")
}

/**
 * Copies the helper's release APK into a generated assets directory. AGP wires
 * this directory into the variant's asset sources; the asset name is what
 * HelperApk reads at runtime.
 */
abstract class CopyShellHelperApkTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val helperApk: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copyApk() {
        val output = outputDir.get().asFile
        output.mkdirs()
        helperApk.get().asFile.copyTo(
            File(output, "idupi-shell-helper.apk"),
            overwrite = true
        )
    }
}
