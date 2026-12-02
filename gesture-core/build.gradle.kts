import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM: the gesture detector shared by the watch app, unit tests and the desktop replay tool.
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
}

application { mainClass.set("dev.galaxywatchlab.gesture.ReplayKt") }

// Relative paths passed to `run --args=...` resolve from the repo root.
tasks.named<JavaExec>("run") { workingDir = rootProject.projectDir }
