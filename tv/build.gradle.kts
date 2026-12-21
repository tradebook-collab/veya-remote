plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.veya.tv"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.veya.tv.v14"
        minSdk = 21
        targetSdk = 28
        versionCode = 1
        versionName = "1.4"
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
