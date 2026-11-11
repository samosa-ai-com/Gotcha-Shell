plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A throwaway key for the "wrongkey" build, generated on first use and kept
// in build/, so nothing secret is committed.
val wrongKeystore = layout.buildDirectory.file("wrongkey.jks")
val generateWrongKey = tasks.register<Exec>("generateWrongKey") {
    val out = wrongKeystore.get().asFile
    outputs.file(out)
    onlyIf { !out.exists() }
    doFirst { out.parentFile.mkdirs() }
    commandLine(
        "keytool", "-genkeypair", "-keystore", out.absolutePath, "-storepass", "wrongkey",
        "-keypass", "wrongkey", "-alias", "wrong", "-keyalg", "RSA", "-keysize", "2048",
        "-validity", "365", "-dname", "CN=Wrong Key",
    )
}

android {
    namespace = "com.gotcha.shell.testclient"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gotcha.shell.testclient"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.0.1"
    }

    // The service's AIDL, used as is: this is the copy Gotcha will carry.
    sourceSets.getByName("main").aidl.srcDir("../app/src/main/aidl")

    signingConfigs {
        create("wrongkey") {
            storeFile = wrongKeystore.get().asFile
            storePassword = "wrongkey"
            keyAlias = "wrong"
            keyPassword = "wrongkey"
        }
    }

    buildTypes {
        // Same package, different signing key: must be refused by the service.
        create("wrongkey") {
            initWith(getByName("debug"))
            signingConfig = signingConfigs.getByName("wrongkey")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions.jvmTarget = "17"
    buildFeatures.aidl = true
}

tasks.matching { it.name == "packageWrongkey" || it.name == "validateSigningWrongkey" }
    .configureEach { dependsOn(generateWrongKey) }
