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

// PRoot (GPL-2.0), talloc (LGPL-3.0) and libandroid-shmem (BSD-3) are not
// part of this product: they are downloaded at first use and run as a
// separate process (docs/licensing.md). A developer can still build a debug
// APK that carries its own copy for offline work with -PbundleProot=true.
val bundleProot = (project.findProperty("bundleProot") as String? ?: "false").toBoolean()

// Where the runtime bundle is fetched from. The default is the production
// backend; pass -PbackendBaseUrl=... to point a build at a staging server or
// a local tunnel without editing any source. The path appended to it is the
// contract in docs/air-backend-requirement.md.
val backendBaseUrl = (project.findProperty("backendBaseUrl") as String?
    ?: "https://api.samosa-ai.com").trimEnd('/')

// A released APK must never carry PRoot: it is GPL-2.0, and distributing its
// bytes would put the whole product's licensing in question
// (docs/licensing.md). A debug build may carry it for offline work; a
// release build may not, so refuse the combination outright rather than
// trust a reviewer to notice it.
if (bundleProot) {
    // Match on the requested tasks, not just names containing "elease": a
    // composite task such as `assemble` or `build` also builds the release
    // variant, and a name filter would let it through.
    val tasks = gradle.startParameter.taskNames.ifEmpty { listOf("assemble") }
    val releaseRequested = tasks.any { name ->
        val leaf = name.substringAfterLast(':')
        leaf in setOf("assemble", "build", "package", "install", "bundle") ||
            leaf.contains("elease", ignoreCase = true)
    }
    check(!releaseRequested) {
        "bundleProot=true cannot be combined with a task that builds the release variant " +
            "(${tasks.joinToString()}). PRoot is GPL-2.0 and must never ship in a released APK; " +
            "see docs/licensing.md."
    }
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
        versionCode = 5
        versionName = "0.2.0"
        ndk.abiFilters += "arm64-v8a"
        externalNativeBuild.cmake.arguments += "-DGOTCHA_BUNDLE_PROOT=${if (bundleProot) "ON" else "OFF"}"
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
            buildConfigField("boolean", "BUNDLED_PROOT", bundleProot.toString())
            buildConfigField("String", "BACKEND_BASE_URL", "\"$backendBaseUrl\"")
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
            buildConfigField("boolean", "BUNDLED_PROOT", bundleProot.toString())
            buildConfigField("String", "BACKEND_BASE_URL", "\"$backendBaseUrl\"")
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
    // shellspawn is ours; the runtime's binaries are downloaded, not packaged.
    // Legacy packaging keeps libshellspawn.so as a real file in
    // nativeLibraryDir, which is where System.loadLibrary looks for it.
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

// The licence boundary, enforced. Not a style check: if one of these ever
// appears in a release APK, the product is distributing GPL or LGPL binaries
// and docs/licensing.md is no longer true. The CMake option is supposed to
// prevent it; this proves it, from the artefact rather than from the build
// configuration, so it also catches a dependency or an asset that smuggles
// one in.
val forbiddenApkLibs = listOf("libproot.so", "libprootloader.so", "libtalloc.so", "libandroid-shmem.so")

val checkReleaseApkLicences = tasks.register("checkReleaseApkLicences") {
    group = "verification"
    description = "Fails when a release APK contains a GPL or LGPL binary."
    val apkDir = layout.buildDirectory.dir("outputs/apk/release")
    val forbidden = forbiddenApkLibs
    doLast {
        val dir = apkDir.get().asFile
        val apks = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".apk") }
        if (apks.isEmpty()) {
            throw GradleException("No release APK to check in $dir")
        }
        apks.forEach { apk ->
            val hits = ZipFile(apk).use { zip ->
                zip.entries().toList().map { it.name }
                    .filter { name -> forbidden.any { name == it || name.endsWith("/$it") } }
            }
            if (hits.isNotEmpty()) {
                throw GradleException(
                    "${apk.name} contains ${hits.joinToString()}. PRoot, its loader, talloc and " +
                        "libandroid-shmem are GPL-2.0, LGPL-3.0 and BSD-3 licensed and must never " +
                        "ship in this APK. See docs/licensing.md.",
                )
            }
            logger.lifecycle("Licence check: ${apk.name} carries no GPL or LGPL binary")
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy(checkReleaseApkLicences)
}
