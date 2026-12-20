plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.lemur9.lemurtv"
    buildToolsVersion = "37.0.0"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "io.github.lemur9.lemurtv"
        minSdk = 26
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-dev"
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity)
    implementation(libs.tv)
    implementation(libs.okhttp)
    implementation(libs.coil)
    implementation(libs.coil.network)
    implementation(libs.qr)
    implementation(libs.mpv)
    implementation(libs.media3.engine)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
}
