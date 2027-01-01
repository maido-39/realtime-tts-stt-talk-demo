plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.talkkit"
    compileSdk = 36
    defaultConfig { minSdk = 31 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // The Koyori voice is the same vendored build the web app uses.
    sourceSets["main"].assets.srcDir("../../public/vendor/koyori")
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    implementation("com.google.ai.edge.litert:litert-npu-runtime-qualcomm:2.5.0")
    implementation("com.qualcomm.qti:qnn-runtime:2.53.0")
    implementation("org.apache.commons:commons-compress:1.28.0")
    // The version that libsherpa-onnx-jni.so was built against; both use the one libonnxruntime.so.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.17.1")
    // Unit tests run the same engine code on the PC.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.17.1")
    testImplementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
}
configurations.matching { it.name.contains("UnitTest") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}
tasks.withType<Test>().configureEach { testLogging { showStandardStreams = true } }
