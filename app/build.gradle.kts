plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.veya.remote"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.veya.remote.blehid34"
        minSdk = 28
        targetSdk = 32
        versionCode = 34
        versionName = "3.4-ble-diagnostics"
    }
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
