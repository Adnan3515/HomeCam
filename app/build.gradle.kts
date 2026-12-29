plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.afcam.viewer"
    compileSdk = 36

    defaultConfig {
        // The app was called HomeCam. This ID must stay: with another one, phones see a different app and can't update.
        applicationId = "com.homecam.viewer"
        minSdk = 24
        targetSdk = 34
        versionCode = 11
        versionName = "1.7"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // The EZVIZ / Hikvision native libraries ship for ARM only.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // Device tests run against the same build people install.
    testBuildType = "release"

    buildTypes {
        release {
            isMinifyEnabled = false
            // Not debuggable: USB / adb can't read the app's private data (saved passwords, recordings).
            isDebuggable = false
            // Signed with the debug key so it can be side-loaded without extra setup.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    packaging {
        // The SDK loads some .so files by path, so keep them extracted on install.
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Official EZVIZ Open Platform SDK (cloud live/playback + bundled Hikvision HCNetSDK for LAN).
    implementation("io.github.ezviz-open:ezviz-sdk:5.34")
    // Since SDK 4.19 these must be supplied by the app.
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
    implementation("com.google.code.gson:gson:2.11.0")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.biometric:biometric:1.1.0")
    // QR codes (Hik-Connect device QR on the Platform access page).
    implementation("com.google.zxing:core:3.5.3")
    // Scanning: the camera and a decoder that works on the phone, without Google services.
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("io.github.zxing-cpp:android:2.3.0")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // Draws the real screens on the PC (ScreenTest).
    testImplementation("org.robolectric:robolectric:4.14.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
