plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

import java.util.Properties
import java.util.zip.ZipFile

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

// PRoot (GPL-2.0), talloc (LGPL-3.0) and libandroid-shmem (BSD-3) are built
// from source into every APK and run as a separate process
// (app/src/main/assets/licenses/proot-SOURCE.txt).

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
        versionCode = 6
        versionName = "0.3.0"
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
        // It is machine-specific, so a developer whose ~/.android/debug.keystore
        // is not the one this was taken from cannot test the service at all:
        // every call fails with "Caller uid ... is not allowed". Override it
        // with -PdebugCertSha256=... (or local.properties) rather than editing
        // this pin, and never let an unpinned caller through instead.
        val debugCert = (project.findProperty("debugCertSha256") as String?)
            ?: "a1f5f254283cb7e4e4d167503fe645adb7fcda1d319865e46cfa21b57da04d91"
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
    // shellspawn is ours, as are PRoot, its loader, talloc and
    // libandroid-shmem, built from source by CMake above.
    // Legacy packaging keeps them as real files in
    // nativeLibraryDir, which is where the app loads and execs them from.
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

// The licence boundary, enforced. The release APK must carry PRoot, its
// loader, talloc and libandroid-shmem (built from source by CMake above),
// our own libshellspawn.so, and the licence texts for the third-party
// libraries. A build that drops any of them is broken: without PRoot the
// shell cannot run, and without the licence texts the distribution is
// incomplete (see app/src/main/assets/licenses/proot-SOURCE.txt). The check
// runs against the artefact rather than the build configuration, so it also
// catches a dependency or an asset that removes or renames one.
val requiredApkLibs =
    listOf("libproot.so", "libprootloader.so", "libtalloc.so", "libandroid-shmem.so", "libshellspawn.so")
val requiredApkLicences = listOf(
    "proot-GPL-2.0.txt",
    "talloc-LGPL-3.0.txt",
    "libandroid-shmem-BSD-3-Clause.txt",
    "proot-SOURCE.txt",
)

val checkReleaseApkLicences = tasks.register("checkReleaseApkLicences") {
    group = "verification"
    description = "Fails when a release APK lacks a bundled native library or licence text."
    val apkDir = layout.buildDirectory.dir("outputs/apk/release")
    val libs = requiredApkLibs
    val licences = requiredApkLicences
    doLast {
        val dir = apkDir.get().asFile
        val apks = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".apk") }
        if (apks.isEmpty()) {
            throw GradleException("No release APK to check in $dir")
        }
        apks.forEach { apk ->
            val entries = ZipFile(apk).use { zip -> zip.entries().toList().map { it.name } }
            val missingLibs = libs.filter { lib -> entries.none { it == "lib/arm64-v8a/$lib" } }
            if (missingLibs.isNotEmpty()) {
                throw GradleException(
                    "${apk.name} is missing ${missingLibs.joinToString()}. PRoot, its loader, talloc, " +
                        "libandroid-shmem and libshellspawn.so are built into every APK; " +
                        "see app/src/main/assets/licenses/proot-SOURCE.txt.",
                )
            }
            val missingLicences = licences.filter { licence ->
                entries.none { it == "assets/licenses/$licence" }
            }
            if (missingLicences.isNotEmpty()) {
                throw GradleException(
                    "${apk.name} is missing licence texts ${missingLicences.joinToString()} " +
                        "under assets/licenses/.",
                )
            }
            logger.lifecycle("Licence check: ${apk.name} carries the bundled runtime and its licences")
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy(checkReleaseApkLicences)
}
