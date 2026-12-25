pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "SkiIn2"
// core: plain Kotlin, no Android. Everything that can be tested on the PC lives there.
include(":core")
include(":app")
// map3d: the 3D mountain map (Android library, OpenGL ES 3.0), drawn from the site document.
include(":map3d")
