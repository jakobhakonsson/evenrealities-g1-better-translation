import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.g1translate"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.g1translate"
        minSdk = 33
        targetSdk = 35
        versionCode = providers.gradleProperty("versionCode").get().toInt()
        versionName = providers.gradleProperty("versionName").get()
        buildConfigField("String", "UPDATE_URL", "\"${providers.gradleProperty("updateUrl").get()}\"")
        ndk { abiFilters += "arm64-v8a" }
    }
    // Same key for every build, so a new version installs over the old one. Not in the repository.
    val key = rootProject.file("g1translate.keystore")
    val keyDetails = rootProject.file("signing.properties")
    if (key.exists() && keyDetails.exists()) signingConfigs.create("own") {
        val details = Properties().apply { keyDetails.reader().use(::load) }
        storeFile = key
        storePassword = details.getProperty("storePassword")
        keyAlias = details.getProperty("keyAlias")
        keyPassword = storePassword
    }
    buildTypes {
        release { signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures { viewBinding = true; buildConfig = true }
    packaging {
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
