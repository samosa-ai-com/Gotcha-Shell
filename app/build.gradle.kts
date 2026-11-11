plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun stringArray(vararg values: String): String =
    values.joinToString(prefix = "{", postfix = "}") { "\"$it\"" }

android {
    namespace = "com.gotcha.shell"
    compileSdk = 34
    // NDK 28 emits 16 KB-aligned LOAD segments for the static PRoot loader;
    // older NDKs accepted the flag but still produced 4 KB segments.
    ndkVersion = "28.2.13676358"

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
        // Callers allowed to use the service, and the signing certificates
        // (SHA-256) they must carry. Release accepts only Gotcha's release key.
        val gotchaReleaseCert = "995ce4ebded0512b93bb558aa89ad0ee37e2220adbc82c8d1a1b26762482063b"
        // Android SDK default debug key; every debug build on one machine shares it.
        val debugCert = "a1f5f254283cb7e4e4d167503fe645adb7fcda1d319865e46cfa21b57da04d91"
        debug {
            buildConfigField("String[]", "ALLOWED_CALLERS", stringArray("com.gotcha", "com.gotcha.shell.testclient"))
            buildConfigField("String[]", "PINNED_CERT_SHA256", stringArray(gotchaReleaseCert, debugCert))
        }
        release {
            isMinifyEnabled = false
            buildConfigField("String[]", "ALLOWED_CALLERS", stringArray("com.gotcha"))
            buildConfigField("String[]", "PINNED_CERT_SHA256", stringArray(gotchaReleaseCert))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions.jvmTarget = "17"
    buildFeatures {
        buildConfig = true
        aidl = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // PRoot and its loader ship as lib*.so so the installer extracts them to
    // nativeLibraryDir, the one app location Android lets us execute from.
    packaging.jniLibs.useLegacyPackaging = true
    lint {
        abortOnError = true
        lintConfig = file("lint.xml")
    }
}

dependencies {
    implementation("org.apache.commons:commons-compress:1.27.1")
    testImplementation("junit:junit:4.13.2")
}
