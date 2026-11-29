plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNo = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.btcquant.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.btcquant.app"
        minSdk = 24
        targetSdk = 34
        versionCode = runNo
        versionName = "1.0.$runNo"
    }
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.work:work-runtime:2.9.1")
}
