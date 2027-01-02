import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * Signing: if keystore.properties exists (never commit it — see
 * docs/PLAYSTORE.md), release builds are signed with it. Otherwise the
 * release APK is unsigned (CI still builds it; Play upload needs a key).
 */
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasSigning = keystoreProps.getProperty("storeFile") != null

android {
    namespace = "com.unanamorphic.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.unanamorphic.app"
        // Android 8.0+ — MediaCodec/MediaMuxer maturity, ~all active devices.
        minSdk = 26
        targetSdk = 35
        // CI injects a monotonic run number so every artifact is versioned;
        // local builds start at 1. Bump in keystore.properties era manually.
        val ciRun = System.getenv("CI_RUN_NUMBER")?.toIntOrNull()
        versionCode = ciRun ?: 1
        versionName = "1.3.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-O3", "-std=c++17", "-fno-exceptions", "-fno-rtti")
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile")!!)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // v1: no minify — native/JNI + reflection safety first; enable
            // R8 after the first on-device QA (see docs/ROADMAP.md).
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // Pin the NDK so CI and Android Studio download the identical toolchain.
    ndkVersion = "27.0.12077973"

    buildFeatures {
        prefab = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // Professional playback engine (better codec handling, first-frame
    // rendering, precise error reporting than platform MediaPlayer).
    implementation("androidx.media3:media3-exoplayer:1.4.1")

    testImplementation("junit:junit:4.13.2")
}
