plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.talkdemo"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.talkdemo"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    // The Hexagon skeleton library is loaded by path, so native libraries must be unpacked on install.
    // The models are compiled for Hexagon v75 (SM8650), so the other QNN variants would only add 200 MB.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += listOf("**/libQnnHtpPrepare.so", "**/libQnnGpu.so", "**/libQnnDsp*.so", "**/libQnnHtpV6*.so", "**/libQnnHtpV73*.so", "**/libQnnHtpV79*.so", "**/libQnnHtpV8*.so")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android { testOptions { unitTests { isIncludeAndroidResources = true } } }
dependencies {
    implementation(project(":kit"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
