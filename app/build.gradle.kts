import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

// Build id shown on the main screen and written into exports: short git hash (a "+" when the
// working tree differs from it) and the build time.
fun gitOut(vararg args: String): String = try {
    val p = ProcessBuilder(listOf("git") + args).directory(rootDir).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader().readText().trim()
    if (p.waitFor() == 0) out else ""
} catch (e: Exception) {
    ""
}
val gitHash: String = gitOut("rev-parse", "--short", "HEAD").ifEmpty { "nogit" } +
    (if (gitOut("status", "--porcelain", "--untracked-files=no").isNotEmpty()) "+" else "")
// The sync server every fresh install talks to (server/fly.toml). The shared key is read from
// server/.fly-api-key, which is in git for now (to be replaced before any store release);
// without that file the build has no default server.
val defaultApiKey: String = rootProject.file("server/.fly-api-key").let { if (it.isFile) it.readText().trim() else "" }
val defaultServerUrl: String = if (defaultApiKey.isEmpty()) "" else "https://skiin-sync.fly.dev"
val buildTime: String = SimpleDateFormat("yyMMdd-HHmm").format(Date())

android {
    namespace = "app.skiin"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.skiin"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.1"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$defaultServerUrl\"")
        buildConfigField("String", "DEFAULT_API_KEY", "\"$defaultApiKey\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideloaded app: sign release with the debug key so it is installable out of the box.
            signingConfig = signingConfigs.getByName("debug")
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
        viewBinding = true
        buildConfig = true
    }
    androidResources {
        // the resort packs are read by offset straight from the APK (resorts/Resorts.kt)
        noCompress += "skibin"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

ksp {
    arg("room.incremental", "true")
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.lifecycle:lifecycle-service:2.9.2")
    implementation("androidx.lifecycle:lifecycle-process:2.9.2")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")

    implementation("androidx.work:work-runtime-ktx:2.10.3")

    implementation("com.google.android.gms:play-services-location:21.3.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    // Firebase Cloud Messaging WITHOUT the google-services plugin: FirebaseApp is initialised
    // at runtime by sync.PushWake from values stored in Prefs (see CONTRACTS.md).
    implementation(platform("com.google.firebase:firebase-bom:34.18.0"))
    implementation("com.google.firebase:firebase-messaging")

    // JVM unit tests (app/src/test): the consensus merge of map edits and the CSV round trip
    testImplementation("junit:junit:4.13.2")
    // the real JSON parser instead of the empty one of the android stub: the tests read the shipped planets
    testImplementation("org.json:json:20180813")
}
