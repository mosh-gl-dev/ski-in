plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The 3D mountain map: draws a site document (core SiteDoc) and its height grid with hand-written OpenGL ES 3.0.
// All the maths (mesh, draping, camera, level of detail) is plain Kotlin and is tested on the PC.
android {
    namespace = "app.skiin.map3d"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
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
    }
    lint {
        abortOnError = false
    }
    testOptions {
        unitTests.all {
            // optional inputs of the tests, see src/test: real recordings and the WebGL export folder
            it.environment("SKIIN_REAL_CSV", System.getenv("SKIIN_REAL_CSV") ?: "")
            it.systemProperty("map3d.export", (project.findProperty("map3dExport") as String?) ?: "")
            it.inputs.property("map3d.export", (project.findProperty("map3dExport") as String?) ?: "")
            it.maxHeapSize = "1g"
        }
    }
}

dependencies {
    api(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    testImplementation("junit:junit:4.13.2")
}
