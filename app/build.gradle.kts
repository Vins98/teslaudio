plugins {
 id("com.android.application")
 id("org.jetbrains.kotlin.android")
}
android {
 namespace = "it.teslaudio.android"
 compileSdk = 35
 defaultConfig { applicationId = "it.teslaudio.android"; minSdk = 26; targetSdk = 34; versionCode = 1; versionName = "1.0.0-beta" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
 buildFeatures { viewBinding = false }
}
