plugins {
    id("com.android.application")
}

android {
    namespace = "com.phonemcp"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.phonemcp"
        minSdk = 26
        targetSdk = 34
        versionCode = 58
        versionName = "6.32"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

android {
    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    // On-device OCR. The PP-OCRv4 models go in app/src/main/assets/ocr/ (build.sh downloads them).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.2")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
