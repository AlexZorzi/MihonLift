import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.services)
    alias(libs.plugins.firebase.crashlytics)
}

// Prebuilt ncnn (Tencent/ncnn 20260113, android-vulkan), copied from the upscale fork.
val ncnnSdkDir: String = rootProject.file("third_party/ncnn-20260113-android-vulkan")
    .absolutePath.replace('\\', '/')

// Qualcomm AI Runtime (QAIRT) subset: QNN headers + libQnnHtp.so (CMake check) + libQnnModelDlc.so.
// Copied from the SDK zip; proprietary, not in git. Without it the app builds Vulkan + MediaTek only.
// Its version must match libs.versions.qnnRuntime (the HTP runtime AAR from Maven).
val qnnSdk = rootProject.file("third_party/qairt-2.52.0.261104")
val qnnSdkDir: String? = qnnSdk.takeIf { it.resolve("include/QNN/QnnInterface.h").isFile }
    ?.absolutePath?.replace('\\', '/')
val qnnJniLibsDir = layout.buildDirectory.dir("generated/qnnJniLibs")
val stageQnnDlcRuntime = qnnSdkDir?.let { sdk ->
    tasks.register<Sync>("stageQnnDlcRuntime") {
        // DLC composition library; libQnnHtp / HtpPrepare / System / Stub / Skel come from the AAR.
        from(file("$sdk/lib/aarch64-android/libQnnModelDlc.so"))
        into(qnnJniLibsDir.map { it.dir("arm64-v8a") })
    }
}

// Samsung Exynos 2500 / 2600 NPU: the AI LiteCore SDK (confidential, not in git) plus the LiteRT
// Samsung compiler plugin and dispatch library, which Google doesn't publish: build them from the
// LiteRT source tag matching libs.versions.litert into third_party/litert-samsung-<version>/arm64-v8a.
// Without both, the app builds without Exynos NPU support.
val exynosSdk = rootProject.file("third_party").listFiles { f -> f.name.startsWith("exynos-ai-litecore-") }
    ?.maxByOrNull { it.name }?.resolve("lib/arm64-v8a")?.takeIf { it.resolve("libgraph_wrapper.so").isFile }
val litertSamsung = rootProject.file("third_party/litert-samsung-${libs.versions.litert.get()}/arm64-v8a")
    .takeIf { it.resolve("libLiteRtDispatch_Samsung.so").isFile && it.resolve("libLiteRtCompilerPlugin_Samsung.so").isFile }
val exynosJniLibsDir = layout.buildDirectory.dir("generated/exynosJniLibs")
val stageExynosRuntime = if (exynosSdk != null && litertSamsung != null) {
    tasks.register<Sync>("stageExynosRuntime") {
        // The plugin dlopens libgraph_wrapper / libgraphgen_api by name, so the SDK ships beside it.
        from(exynosSdk) { include("*.so") }
        from(litertSamsung) { include("*.so") }
        into(exynosJniLibsDir.map { it.dir("arm64-v8a") })
    }
} else {
    null
}

// Release version from CI: -PreleaseVersion=1.2.3 (the tag without "v"). versionCode is derived
// from it (1.2.3 -> 10203) so every release installs as an update over the last one.
val releaseVersion: String? = providers.gradleProperty("releaseVersion").orNull?.removePrefix("v")
fun versionCodeOf(v: String): Int {
    val parts = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: error("Bad version '$v': use MAJOR.MINOR.PATCH") }
    require(parts.size in 1..3 && parts.all { it in 0..99 }) { "Bad version '$v': use MAJOR.MINOR.PATCH, each 0-99" }
    val (major, minor, patch) = parts + List(3 - parts.size) { 0 }
    return (major * 10000 + minor * 100 + patch).coerceAtLeast(1)
}

// Commit builds from CI: -PcommitSha=abc1234. Their version name is the short commit, and they never
// check for updates (BuildConfig.COMMIT_BUILD).
val commitSha: String? = providers.gradleProperty("commitSha").orNull?.takeIf { it.isNotBlank() }
// CI passes -PciVersionCode (1000 + the number of commits) for releases and commit builds alike, so
// every CI build installs as an update over any older one, whichever kind it is.
val ciVersionCode: Int? = providers.gradleProperty("ciVersionCode").orNull?.let {
    it.toIntOrNull() ?: error("Bad ciVersionCode '$it'")
}

// Release signing: keystore.properties (git-ignored) in the project, else the one next to the
// keystore in ~/.android/keystores. Keys: storeFile, storePassword, keyAlias, keyPassword.
// Without either, release builds are unsigned.
val signingProps = listOf(
    rootProject.file("keystore.properties"),
    File(System.getProperty("user.home"), ".android/keystores/mihonlift-release.properties"),
).firstOrNull { it.isFile }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

// Languages the app is translated into: one res/values-xx/strings.xml per language (see
// docs/TRANSLATING.md). Read here so the in-app language list needs no code change for a new one.
val appLanguages: List<String> = file("src/main/res").listFiles().orEmpty()
    .filter { it.isDirectory && it.name.startsWith("values-") && File(it, "strings.xml").isFile }
    .mapNotNull { dir ->
        val q = dir.name.removePrefix("values-")
        when {
            q.startsWith("b+") -> q.removePrefix("b+").replace('+', '-') // values-b+sr+Latn -> sr-Latn
            Regex("[a-z]{2,3}").matches(q) -> q // values-de -> de
            Regex("[a-z]{2,3}-r[A-Z]{2}").matches(q) -> q.replace("-r", "-") // values-pt-rBR -> pt-BR
            else -> null // night, v31, ... are not languages
        }
    }
    .sorted()

android {
    namespace = "com.owlynights.mihonlift"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.owlynights.mihonlift"
        minSdk = 29
        targetSdk = 37
        versionCode = ciVersionCode ?: releaseVersion?.let(::versionCodeOf) ?: 1
        versionName = commitSha ?: releaseVersion ?: "0.1.0"
        buildConfigField("boolean", "COMMIT_BUILD", (commitSha != null).toString())
        // "en" first: the language of res/values (res/resources.properties).
        buildConfigField("String[]", "LANGUAGES", (listOf("en") + appLanguages).joinToString(",", "{", "}") { "\"$it\"" })

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // arm64 for real phones, x86_64 for the emulator.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DNCNN_SDK_DIR=$ncnnSdkDir", "-DANDROID_STL=c++_static")
                // Enables MIHON_ENABLE_QNN=1 for arm64 (see CMakeLists.txt).
                if (qnnSdkDir != null) arguments += "-DQNN_SDK_DIR=$qnnSdkDir"
            }
        }
    }

    sourceSets {
        getByName("main") {
            if (stageQnnDlcRuntime != null) jniLibs.directories.add(qnnJniLibsDir.get().asFile.path)
            if (stageExynosRuntime != null) jniLibs.directories.add(exynosJniLibsDir.get().asFile.path)
        }
    }

    packaging {
        jniLibs {
            // QNN loads the Hexagon skel libraries from nativeLibraryDir via ADSP_LIBRARY_PATH,
            // so native libraries must be extracted on install.
            useLegacyPackaging = true
            excludes += listOf(
                "**/libQnnDsp.so",
                "**/libQnnDspV66Skel.so",
                "**/libQnnDspV66Stub.so",
                "**/libQnnGpu.so",
                "**/libQnnHtpV68Skel.so",
                "**/libQnnHtpV68Stub.so",
            )
            // Hexagon DSP binaries can't be stripped by the Android toolchain.
            keepDebugSymbols += listOf("**/libQnnHtpV*Skel.so")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (signingProps != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // ncnn models are read by path after extraction; keep them uncompressed in the APK.
        noCompress += listOf("bin", "param", "dlc", "tflite")
        // Lists the app's languages for Android 13+ (Settings › Apps › MihonLift › Language),
        // from the values-xx folders. The default (values/) language is in res/resources.properties.
        generateLocaleConfig = true
    }
}

listOfNotNull(stageQnnDlcRuntime, stageExynosRuntime).forEach { stage ->
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }
        .configureEach { dependsOn(stage) }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    // Per-app language on Android 10-12 (AppCompatDelegate.setApplicationLocales).
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.imagedecoder)
    // NPU runtimes (arm64). Qualcomm HTP via QNN; MediaTek (NeuroPilot) and Google Tensor via LiteRT.
    // The LiteRT vendor runtimes must match the litert version.
    // Native libraries only (dlopen from C++); runtimeOnly keeps their Kotlin APIs off the compile classpath.
    // Only with the QAIRT SDK: without it the QNN code isn't compiled and ~74 MB of runtime would be dead weight.
    if (qnnSdkDir != null) runtimeOnly(libs.qnn.runtime)
    runtimeOnly(libs.litert)
    runtimeOnly(libs.litert.npu.mediatek)
    runtimeOnly(libs.litert.npu.google.tensor)
    // Analytics + crash reports; collection is gated by the user's choice (see analytics/Analytics.kt).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}
