plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

import java.util.Properties

fun stringArray(vararg values: String): String =
    values.joinToString(prefix = "{", postfix = "}") { "\"$it\"" }

// Release signing uses Gotcha's keystore: the signature permission, the
// caller check and Gotcha's checkSignatures() before binding all require the
// two apps to carry the same certificate. The values come from the gitignored
// local.properties (CI writes them there from secrets) and are never logged.
val signingKeys = listOf("RELEASE_STORE_FILE", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val presentSigningKeys = signingKeys.filter { !localProps.getProperty(it).isNullOrBlank() }
check(presentSigningKeys.isEmpty() || presentSigningKeys.size == signingKeys.size) {
    "local.properties sets only some release signing properties; set all of ${signingKeys.joinToString()}"
}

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
        versionCode = 3
        versionName = "0.1.1"
        ndk.abiFilters += "arm64-v8a"
    }

    signingConfigs {
        if (presentSigningKeys.isNotEmpty()) {
            create("release") {
                storeFile = file(localProps.getProperty("RELEASE_STORE_FILE"))
                storePassword = localProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = localProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = localProps.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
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
            // Without the keystore the release APK stays unsigned and cannot be
            // installed. There is deliberately no fallback to the debug key: a
            // debug-signed release would be refused by Gotcha anyway, and would
            // only confuse testers.
            signingConfig = signingConfigs.findByName("release")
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
