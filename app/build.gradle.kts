import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional settings, in local.properties (never committed) or as -P options:
//   addon.dir  a folder with java/ and assets/ to build in; it must define ADDON (see Addon.kt)
//   app.id     another application ID
val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
fun setting(name: String) = providers.gradleProperty(name).orNull ?: local.getProperty(name)
val addon = setting("addon.dir")?.let { rootProject.file(it) }

android {
    namespace = "dev.moviefinder"
    compileSdk = 37
    defaultConfig {
        applicationId = setting("app.id") ?: "dev.moviefinder"; minSdk = 30; targetSdk = 36; versionCode = 12; versionName = "0.9"
    }
    buildFeatures { compose = true }
    sourceSets.getByName("main") {
        kotlin.directories.add(if (addon != null) "$addon/java" else "src/standalone/java")
        if (addon != null) assets.directories.add("$addon/assets")
    }
    buildTypes { release {
        isMinifyEnabled = true; isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        signingConfig = signingConfigs.getByName("debug") // for installing it yourself; use your own key to distribute it
    } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.05.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("io.coil-kt.coil3:coil-compose:3.4.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.4.0")
}
