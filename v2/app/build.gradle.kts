import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildTime: String = SimpleDateFormat("yyMMdd-HHmm").format(Date())

android {
    namespace = "app.skiin"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.skiin"
        minSdk = 26
        targetSdk = 35
        versionCode = 200
        versionName = "2.0-dev"
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }
    buildTypes {
        debug {
            // installs beside the old app and never touches its recordings
            applicationIdSuffix = ".next"
        }
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        abortOnError = false
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
