plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
}

application {
    mainClass.set("io.github.hariprashadravikumar.skyglass.desktop.PreviewKt")
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

// Renders the Moon and planet surfaces to PNG files for review: gradle :desktop:surfacePreview
tasks.register<JavaExec>("surfacePreview") {
    group = "application"
    description = "Renders procedural Moon and planet surfaces to /tmp/surfaces"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.hariprashadravikumar.skyglass.desktop.SurfacePreviewKt")
    args("/tmp/surfaces")
}
