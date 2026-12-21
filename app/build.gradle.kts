plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.frase.probe"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.frase.probe"
        minSdk = 29 // Android 10: the first version that lets an app hear other apps' audio
        targetSdk = 35
        versionCode = 7
        versionName = "0.7"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // phones only
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug") // test build: installable, not for the Play Store
        }
    }
    androidResources { noCompress += listOf("onnx","wav") }
    packaging {
        // The app uses only the library's Java interface.
        jniLibs.excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Speech-to-text. get-speech-files.sh downloads this and the Spanish model.
    implementation(files("libs/sherpa-onnx.aar"))
}
