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
    compileSdk = 36
    defaultConfig {
        // Play build: ./gradlew bundleRelease -Pplay=true (no self-updater, no install permission)
        buildConfigField("boolean", "PLAY", (project.findProperty("play") == "true").toString())
        applicationId = "com.owo.drop"
        minSdk = 29          // Wi-Fi Direct groups with our own name/password need Android 10
        targetSdk = 36
        versionCode = 11
        versionName = "1.4.0"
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
    if (project.findProperty("play") == "true") sourceSets.getByName("release").manifest.srcFile("src/play/AndroidManifest.xml")
    // STAR rule: a Play build must NEVER become a website/GitHub APK
    if (project.findProperty("play") == "true") gradle.taskGraph.whenReady { if (allTasks.any { it.project == project && it.name.matches(Regex("package(Release|Debug)")) }) throw GradleException("Play builds are .aab only: run bundleRelease -Pplay=true. Website APKs come from a normal build.") }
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
