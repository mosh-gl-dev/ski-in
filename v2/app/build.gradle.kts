import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    // renders every screen to a PNG on the PC, without a phone (src/test, ScreenShots)
    id("app.cash.paparazzi") version "1.3.5"
    // generates the Room database code (app.skiin.data)
    id("com.google.devtools.ksp") version "2.1.20-2.0.1"
}

ksp {
    // the schema of the database of processed days is kept beside the code: app/schemas
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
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
    implementation(project(":map3d"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    ksp("androidx.room:room-compiler:2.7.2")
    testImplementation("junit:junit:4.13.2")
}

// Paparazzi 1.3.5 writes its own HTML test report with Gradle classes that Gradle 9 no longer has;
// the PNGs are the result here, so the HTML report is switched off.
tasks.withType<Test>().configureEach {
    reports.html.required.set(false)
    // where ScreenShots writes its pictures: SKIIN_SHOTS, or build/shots
    systemProperty("skiin.shots", System.getenv("SKIIN_SHOTS") ?: layout.buildDirectory.dir("shots").get().asFile.path)
    inputs.property("skiin.shots", System.getenv("SKIIN_SHOTS") ?: "")
    outputs.upToDateWhen { false } // the pictures are the result, so the run is never skipped
}
