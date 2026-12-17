plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    // The Samsung Health Data SDK's request classes use @Parcelize; without its runtime every read fails
    // with NoClassDefFoundError: kotlinx.parcelize.Parceler.
    id("org.jetbrains.kotlin.plugin.parcelize")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.nutrirecorder.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nutrirecorder.app"
        minSdk = 29 // Samsung Health Data SDK requires Android 10+
        targetSdk = 36
        versionCode = 11
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The speech library's native code is ~27 MB per ABI: 64-bit ARM only (phones, and emulators on Apple silicon).
        ndk { abiFilters += setOf("arm64-v8a") }
    }

    // Release signing: same key as LiftTracker and Run Analyzer. The keystore and passwords live in
    // ~/.gradle/gradle.properties (HEALTHANALYZER_STORE_FILE, _STORE_PASSWORD, _KEY_ALIAS, _KEY_PASSWORD).
    val storeFilePath = providers.gradleProperty("HEALTHANALYZER_STORE_FILE").orNull
    signingConfigs {
        if (storeFilePath != null) {
            create("release") {
                storeFile = file(storeFilePath.replaceFirst("~", System.getProperty("user.home")))
                storePassword = providers.gradleProperty("HEALTHANALYZER_STORE_PASSWORD").get()
                keyAlias = providers.gradleProperty("HEALTHANALYZER_KEY_ALIAS").get()
                keyPassword = providers.gradleProperty("HEALTHANALYZER_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        debug {
            // Own package (.dev) so debug installs next to the release app (separate data and signature).
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        // The Samsung Health Data SDK AAR ships data-binding classes.
        dataBinding = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    // Exported Room schemas, so instrumented tests can check database migrations.
    sourceSets {
        getByName("androidTest") { assets.srcDir("$projectDir/schemas") }
    }
    packaging {
        resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/*.kotlin_module")
        // sherpa-onnx's JNI library needs only onnxruntime; its C and C++ API libraries are for native callers.
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// The Samsung Health Data SDK isn't redistributed in this repository – see README "Building".
val samsungSdk = file("libs/samsung-health-data-api-1.1.0.aar")
if (!samsungSdk.exists()) {
    throw GradleException(
        "Missing ${samsungSdk.relativeTo(rootDir)}. Download Samsung Health Data SDK 1.1.0 from " +
            "https://developer.samsung.com/health/data and copy libs/samsung-health-data-api-1.1.0.aar into app/libs/.",
    )
}

// sherpa-onnx (speech recognition for the offline X-ASR model) isn't on Maven Central.
val sherpaOnnx = file("libs/sherpa-onnx-1.13.8.aar")
if (!sherpaOnnx.exists()) {
    throw GradleException(
        "Missing ${sherpaOnnx.relativeTo(rootDir)}. Download sherpa-onnx-1.13.8.aar from " +
            "https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.13.8 (SHA-256 633c2432…bd96) into app/libs/.",
    )
}

dependencies {
    // Samsung Health Data SDK (downloaded manually from developer.samsung.com)
    implementation(files("libs/samsung-health-data-api-1.1.0.aar"))
    // Offline speech recognition (the model itself is downloaded in the app, Settings → Voice input).
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
    // Unpacks the downloaded model (.tar.bz2).
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("com.google.code.gson:gson:2.11.0") // required by the SDK and the AI clients
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")

    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    // Espresso before 3.7 calls InputManager.getInstance(), removed on recent Android versions.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.room:room-testing:2.7.2")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")

    // Home-screen widgets (4×1, 4×2, 2×2).
    implementation("androidx.glance:glance-appwidget:1.1.1")
    androidTestImplementation("androidx.glance:glance-appwidget-testing:1.1.1")

    implementation("androidx.health.connect:connect-client:1.1.0")
    // Scheduled automatic backups (local folder / WebDAV), same as Run Analyzer.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Barcode scanning through Google Play services (no camera permission, UI provided by Play services)
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Barcodes in gallery photos (ML Kit through Play services: the model is a downloaded module, not in the APK).
    implementation("com.google.android.gms:play-services-mlkit-barcode-scanning:18.3.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    // AI providers: official Anthropic SDK + OkHttp for OpenAI-compatible, Gemini and ChatGPT endpoints
    implementation("com.anthropic:anthropic-java:3.6.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

kotlin {
    jvmToolchain(17)
}
