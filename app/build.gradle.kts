plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.gotcha.shell"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gotcha.shell"
        minSdk = 30
        // Must stay at 28: from target 29 Android forbids executing files from
        // app storage, which is where PRoot and the rootfs binaries live.
        targetSdk = 28
        versionCode = 1
        versionName = "0.0.1"
        ndk.abiFilters += "arm64-v8a"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions.jvmTarget = "17"
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
