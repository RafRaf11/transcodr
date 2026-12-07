import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "de.rafael.transcodr"
    compileSdk = 37

    defaultConfig {
        applicationId = "de.rafael.transcodr"
        minSdk = 34
        targetSdk = 37
        versionCode = 110
        versionName = "1.1.0"
        // The S23 is arm64; dropping x86_64 halves the APK.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildFeatures { compose = true }

    // Release key lives outside the repo; local.properties points at its properties file
    // (signingProperties=/path/transcodr.properties with storeFile, storePassword, keyAlias, keyPassword).
    val signingFile = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }.getProperty("signingProperties")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (signingFile != null) create("release") {
            val p = Properties().apply { signingFile.inputStream().use { load(it) } }
            storeFile = file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            // No R8: ffmpeg-kit calls back into Java by name from native code.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    packaging {
        // FFmpeg's .so files load straight from the APK (16 KB aligned).
        jniLibs { useLegacyPackaging = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    // Maintained fork of the retired ffmpeg-kit; same API. GPL variant (x264/x265).
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-min-gpl:8.1.7")
    // FFmpegKitConfig needs this at runtime, but the fork's POM doesn't declare it.
    implementation("com.arthenica:smart-exception-java:0.2.1")

    testImplementation("junit:junit:4.13.2")
}
