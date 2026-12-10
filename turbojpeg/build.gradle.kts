// TurboJPEG (libjpeg-turbo 3.1.0, built from source with the NDK, NEON SIMD) behind a tiny JNI bridge.
// The app encodes dash frames with it; where the native library is missing (other ABIs, JVM tests)
// the app falls back to the platform's YuvImage encoder. Licence: see NOTICE.
plugins {
    alias(libs.plugins.androidLibrary)
}

android {
    namespace = "app.dashline.turbojpeg"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
        // Every phone that can run Android Auto's head unit mode is ARM.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
        consumerProguardFiles("consumer-rules.pro")
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
