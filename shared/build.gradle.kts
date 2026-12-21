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
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
}

// 建 Rust cdylib 並複製到 build/native；只有 run 需要，compileKotlin 不依賴
// （CI 的 compile job 沒裝 Rust 也要能編 Kotlin）。
val nativeDir = layout.buildDirectory.dir("native")
val osName = System.getProperty("os.name").lowercase()
val isWindows = osName.contains("windows")
val isMac = osName.contains("mac") || osName.contains("darwin")
val isLinux = osName.contains("linux")

val nativeLibName = when {
    isWindows -> "commander_jni.dll"
    isMac -> "libcommander_jni.dylib"
    else -> "libcommander_jni.so"
}

// 依 Host OS 判斷並搜尋對應平台的 cargo 執行檔 (支援系統 PATH 及 ~/.cargo/bin 預設路徑)
val cargoExec = run {
    val userHome = System.getProperty("user.home")
    val defaultName = if (isWindows) "cargo.exe" else "cargo"
    val cargoInHome = File(userHome, ".cargo/bin/$defaultName")
    if (cargoInHome.exists()) cargoInHome.absolutePath else defaultName
}

val buildNativeCore by tasks.registering(Exec::class) {
    workingDir = rootProject.projectDir
    executable = cargoExec
    args("build", "-p", "commander-jni", "--release")
}

val copyNativeLibs by tasks.registering(Copy::class) {
    dependsOn(buildNativeCore)
    from(rootProject.file("target/release"))
    include(nativeLibName)
    into(nativeDir)
}

val copyResourcesNativeLibs by tasks.registering(Copy::class) {
    dependsOn(buildNativeCore)
    from(rootProject.file("target/release"))
    include(nativeLibName)
    into(layout.projectDirectory.dir("resources/common"))
}

rootProject.subprojects {
    tasks.matching { it.name == "prepareAppResources" }.configureEach {
        dependsOn(copyResourcesNativeLibs)
    }
}

val prepareNativeLibs by tasks.registering {
    dependsOn(copyNativeLibs, copyResourcesNativeLibs)
}

// 封裝：自動將所有專案的 JavaExec (如 :app:run) 繫結 prepareNativeLibs 並設定 native.dir
tasks.withType<JavaExec>().configureEach {
    dependsOn(prepareNativeLibs)
    systemProperty("commander.native.dir", nativeDir.get().asFile.absolutePath)
}

// 封裝：自動將所有專案的打包 task 繫結 prepareNativeLibs
val packagingTasks = setOf(
    "createDistributable", "createReleaseDistributable",
    "packageExe", "packageMsi", "packageDmg", "packageDeb",
    "packageReleaseExe", "packageReleaseMsi", "packageReleaseDmg", "packageReleaseDeb",
    "runDistributable", "runReleaseDistributable",
)
rootProject.subprojects {
    tasks.configureEach {
        if (name in packagingTasks) {
            dependsOn(prepareNativeLibs)
        }
    }
}
