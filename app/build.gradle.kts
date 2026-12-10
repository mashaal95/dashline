plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

android {
    namespace = "app.dashline"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    // Same NDK as :turbojpeg, so packaging can strip its native library.
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "app.dashline"
        // Android Auto's head unit server and MediaCodec getOutputImage are reliable from Android 10.
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = libs.versions.app.versionName.get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets {
        // Test helpers (synthetic frames, PSNR) shared by the JVM tests and the on-device tests.
        getByName("test").kotlin.srcDir("src/sharedTest/kotlin")
        getByName("androidTest").kotlin.srcDir("src/sharedTest/kotlin")
        // The on-device tests compare against the same v1 reference pictures as the JVM tests.
        getByName("androidTest").assets.srcDir("src/test/resources/golden")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/*.version"
            excludes += "/kotlin/**"
            excludes += "DebugProbesKt.bin"
        }
    }
    buildTypes {
        getByName("release") {
            // R8 makes Compose much smoother than a debug build and the APK a fraction of the size.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sideloaded personal build: sign with the local debug key so it installs directly.
            signingConfig = signingConfigs.getByName("debug")
        }
        // Release-speed code without R8, for on-device benchmarks: ./gradlew :app:connectedCheck -Pbenchmark
        create("benchmark") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = false
            // Installs beside the rider's own Dashline instead of replacing it.
            applicationIdSuffix = ".bench"
            matchingFallbacks += listOf("release")
        }
    }
    testBuildType = if (project.hasProperty("benchmark")) "benchmark" else "debug"
    testOptions {
        unitTests {
            // Robolectric reads the merged assets (the AA head unit certificate) and resources.
            isIncludeAndroidResources = true
            all {
                // ./gradlew :app:testDebugUnitTest -PupdateGoldens rewrites the golden fingerprints.
                it.systemProperty("dashline.updateGoldens", project.hasProperty("updateGoldens").toString())
                it.systemProperty("dashline.goldenDir", file("src/test/resources/golden").absolutePath)
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(compose.foundation)
    implementation(compose.animation)
    implementation(compose.material3)
    implementation(compose.ui)
    implementation(libs.material.icons.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(project(":turbojpeg"))

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
