import java.util.Properties
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val ks = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
android {
    namespace = "com.fotoarama.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.fotoarama.app"
        minSdk = 31
        targetSdk = 36
        versionCode = (findProperty("kod") as String?)?.toInt() ?: 4
        versionName = findProperty("surum") as String? ?: "4.0" // GitHub etiketi "v" + bu ad olmalı.
    }
    signingConfigs {
        if (ks.containsKey("password")) create("release") {
            storeFile = rootProject.file("foto-arama.jks")
            storePassword = ks.getProperty("password")
            keyAlias = "foto"
            keyPassword = ks.getProperty("password")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.11.0")
}
