plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A tiny stand-alone APK that instruments ITSELF and injects real multi-touch events (UiAutomation)
// into the 3D viewer of a debug build of the app. It is installed with "adb install -r" and started
// with "adb shell am instrument"; NEVER run it through connectedAndroidTest-style tasks: those
// uninstall the app afterwards and with it every recorded GPS point.
android {
    namespace = "app.skiin.gesturetest"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.skiin.gesturetest"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
