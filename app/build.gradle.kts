plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "ai.skydive.agent"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.skydive.agent"
        minSdk = 26
        targetSdk = 36
        versionCode = 71
        versionName = "4.7.0"
        base.archivesName.set("jarvis-ai")

        // Universal 64-bit + 32-bit Android support (arm64-v8a, armeabi-v7a, x86_64, x86)
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        }

        testInstrumentationRunner = "ai.skydive.agent.DeviceProbe"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("SKYDIVE_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("SKYDIVE_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("SKYDIVE_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("SKYDIVE_KEY_PASSWORD") ?: ""
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("playStore") {
            dimension = "distribution"
            // Google Play policy: bundle 16 KB-aligned liblitertlm_jni.so in the AAB (no runtime .so download).
            // Play 2026-2027 compliance: zero autonomous Accessibility/SMS/NotificationListener permissions.
            buildConfigField("boolean", "ALLOW_DYNAMIC_SO_DOWNLOAD", "false")
            buildConfigField("boolean", "ENABLE_SCREEN_CONTROL", "false")
        }
        create("sideload") {
            dimension = "distribution"
            // Lean direct-download APK: downloads liblitertlm_jni.so on demand from Google Maven.
            buildConfigField("boolean", "ALLOW_DYNAMIC_SO_DOWNLOAD", "true")
            buildConfigField("boolean", "ENABLE_SCREEN_CONTROL", "true")
        }
        create("voiceLite") {
            dimension = "distribution"
            // WhatsApp/Telegram-friendly voice & companion APK (zero Play Protect EFP triggers).
            buildConfigField("boolean", "ALLOW_DYNAMIC_SO_DOWNLOAD", "true")
            buildConfigField("boolean", "ENABLE_SCREEN_CONTROL", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (!System.getenv("SKYDIVE_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        disable += "AutoboxingStateCreation"
    }

    // Android 15+ 16 KB page-size ZIP alignment readiness for Google Play publishing
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

androidComponents {
    onVariants { variant ->
        if (variant.flavorName == "sideload" || variant.flavorName == "voiceLite") {
            variant.packaging.jniLibs.excludes.add("**/liblitertlm_jni.so")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.01.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // On-device AI Brain (Google AI Edge LiteRT-LM — same engine as AntiGem's On-device agent!)
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.0")

    // On-device $0 offline background removal & bilingual OCR (Latin + Devanagari)
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.2")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-devanagari:16.0.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
