// The Android Gradle plugin is declared in app/build.gradle.kts so the engine modules
// build without access to Google's Maven repository.
plugins {
    id("org.jetbrains.kotlin.jvm") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
