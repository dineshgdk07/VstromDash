import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Google's map display reads its key at build time only. Put MAPS_API_KEY=... in
 * local.properties (git-ignored); without it the app builds and simply hides the Google map.
 */
val mapsApiKey: String = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}.getProperty("MAPS_API_KEY").orEmpty()

/**
 * The version comes from the release tag: CI passes -PversionName=1.2.3 for tag v1.2.3. The code
 * is major*10000 + minor*100 + patch, so every tagged release installs over the one before.
 */
val appVersionName: String = (findProperty("versionName") as String?)?.removePrefix("v") ?: "0.1.0"
val appVersionCode: Int = appVersionName.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    .let { (it.getOrElse(0) { 0 } * 10_000) + (it.getOrElse(1) { 0 } * 100) + it.getOrElse(2) { 0 } }
    .coerceAtLeast(1)
    // CI's test builds pass a code that rises with each run, so each installs over the one before.
    .let { code -> (findProperty("versionCode") as String?)?.toIntOrNull() ?: code }

/** Release signing comes from the environment only; keystores never live in the repo. */
val releaseStore: String? = System.getenv("BUMBLEBEE_STORE_FILE")
/** Lets a local release build be debug-signed for testing the minified app: -PdebugSignRelease. */
val debugSignRelease = hasProperty("debugSignRelease")
/**
 * CI signs pull request builds with one fixed debug key when it's given one (see
 * docs/RELEASING.md), so each test build installs over the last. Without it, every CI machine
 * makes its own debug key and a new test build has to replace the old one by uninstalling.
 */
val debugStore: String? = System.getenv("BUMBLEBEE_DEBUG_STORE_FILE")

android {
    namespace = "dev.gdk.bumblebee"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.gdk.bumblebee"
        manifestPlaceholders["MAPS_API_KEY"] = mapsApiKey
        buildConfigField("boolean", "HAS_MAPS_KEY", mapsApiKey.isNotBlank().toString())
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }
    signingConfigs {
        getByName("debug") {
            if (debugStore != null) {
                storeFile = file(debugStore)
                storePassword = System.getenv("BUMBLEBEE_DEBUG_STORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("BUMBLEBEE_DEBUG_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("BUMBLEBEE_DEBUG_KEY_PASSWORD") ?: "android"
            }
        }
        create("release") {
            if (releaseStore != null) {
                storeFile = file(releaseStore)
                storePassword = System.getenv("BUMBLEBEE_STORE_PASSWORD")
                keyAlias = System.getenv("BUMBLEBEE_KEY_ALIAS")
                keyPassword = System.getenv("BUMBLEBEE_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // No silent debug signing: without a keystore the release APK comes out unsigned,
            // unless -PdebugSignRelease asks for a debug-signed one to test locally.
            signingConfig = when {
                releaseStore != null -> signingConfigs.getByName("release")
                debugSignRelease -> signingConfigs.getByName("debug")
                else -> null
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("share.preview", System.getProperty("share.preview") ?: "false")
        }
    }
}

dependencies {
    implementation(project(":core:protocol"))
    implementation(project(":core:ride"))
    implementation(project(":core:ble"))
    implementation(project(":core:ble-android"))
    implementation(project(":core:nav"))
    implementation(project(":core:video"))
    implementation(project(":data:local"))
    implementation(project(":core:snapshot"))
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.splashscreen)
    // Installs the baseline profile (src/main/baseline-prof.txt) on sideloaded release APKs too.
    implementation(libs.androidx.profileinstaller)
    implementation(libs.play.services.location)
    implementation(libs.maps.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.room.ktx)
}
