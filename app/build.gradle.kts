import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// release key lives OUTSIDE the repo: ~/.android-keys/owo-drop.properties (made at release time)
val keyProps = Properties().apply {
    val f = file(System.getProperty("user.home") + "/.android-keys/owo-drop.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
android {
    namespace = "com.owo.drop"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.owo.drop"
        minSdk = 29          // Wi-Fi Direct groups with our own name/password need Android 10
        targetSdk = 34
        versionCode = 4
        versionName = "1.0.3"
    }
    signingConfigs {
        if (keyProps.containsKey("storeFile")) create("release") {
            storeFile = file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        debug { applicationIdSuffix = ".test"; versionNameSuffix = "-test" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
    implementation("androidx.core:core:1.9.0")   // the scanner needs ContextCompat/ActivityCompat (crashed without it)
}
