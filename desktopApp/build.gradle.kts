import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

group = "idv.neo.commander"
version = "1.0-SNAPSHOT"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    // 經 JNI 接 commander-core（Rust cdylib commander_jni），JSON 傳遞。
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
}

// 建 Rust cdylib 並複製到 build/native；只有 run 需要，compileKotlin 不依賴
// （CI 的 compile job 沒裝 Rust 也要能編 Kotlin）。
val nativeDir = layout.buildDirectory.dir("native")
val isWindows = System.getProperty("os.name").lowercase().contains("windows")
val nativeLibName = when {
    isWindows -> "commander_jni.dll"
    System.getProperty("os.name").lowercase().contains("mac") -> "libcommander_jni.dylib"
    else -> "libcommander_jni.so"
}

val buildNativeCore by tasks.registering(Exec::class) {
    workingDir = rootProject.projectDir
    commandLine(
        if (isWindows) "cargo.exe" else "cargo",
        "build", "-p", "commander-jni", "--release",
    )
    doLast {
        val src = rootProject.layout.projectDirectory
            .file("target/release/$nativeLibName").asFile
        val dstDir = nativeDir.get().asFile
        dstDir.mkdirs()
        src.copyTo(dstDir.resolve(nativeLibName), overwrite = true)
    }
}

// Compose Desktop 的 run task 是延遲註冊的，configureEach 等它出現再接。
tasks.withType<JavaExec>().configureEach {
    if (name == "run") {
        dependsOn(buildNativeCore)
        systemProperty("commander.native.dir", nativeDir.get().asFile.absolutePath)
    }
}

compose.desktop {
    application {
        mainClass = "idv.neo.commander.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "OmniCommander"
            packageVersion = "1.0.0"
        }
    }
}
