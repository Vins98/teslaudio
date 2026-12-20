plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseKeystore = System.getenv("TESLAUDIO_KEYSTORE_PATH")
val releaseStorePassword = System.getenv("TESLAUDIO_KEYSTORE_PASSWORD")
val releaseAlias = System.getenv("TESLAUDIO_KEY_ALIAS")
val releaseKeyPassword = System.getenv("TESLAUDIO_KEY_PASSWORD")
val releaseSigningConfigured = listOf(releaseKeystore, releaseStorePassword, releaseAlias, releaseKeyPassword).all { !it.isNullOrBlank() }

android {
    namespace = "it.teslaudio.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.teslaudio.android"
        minSdk = 26
        targetSdk = 34
        versionCode = (findProperty("teslaudioVersionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (findProperty("teslaudioVersionName") as String?) ?: "1.0.0-beta"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("teslaudioRelease") {
                storeFile = file(releaseKeystore!!)
                storePassword = releaseStorePassword
                keyAlias = releaseAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("teslaudioRelease")
            }
            isMinifyEnabled = false
        }
    }

    sourceSets.getByName("main").assets.srcDir(rootProject.file("scripts"))
    buildFeatures { viewBinding = false }
}
