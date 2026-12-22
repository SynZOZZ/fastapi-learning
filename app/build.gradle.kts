plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yahia.yolosensor"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.yahia.yolosensor"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "5.0-yolo11s-depth"
        // Galaxy M52 (and all modern phones) are 64-bit ARM: ship only that native library
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("basira") {
            storeFile = file("basira.keystore")
            storePassword = "basira123"
            keyAlias = "basira"
            keyPassword = "basira123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Fixed key so every new build installs as an update over the old one.
            signingConfig = signingConfigs.getByName("basira")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // Keep the model and wasm uncompressed so they load fast from assets
    androidResources { noCompress += listOf("onnx") }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    val camerax = "1.4.0"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-effects:$camerax")
}
