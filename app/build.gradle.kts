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
        versionCode = 2
        versionName = "2.0"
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
    androidResources { noCompress += listOf("onnx", "wasm") }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
}
