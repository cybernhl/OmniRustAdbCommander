# Implementation Plan: Compose App Refactoring (:shared and :app) - Phase 2 (JNI Native Tasks Relocation)

Refactor the Kotlin/Compose application (`/app`) and `:shared` module so that all JNI native building tasks (`buildNativeCore`, `copyNativeLibs`, `copyResourcesNativeLibs`, `prepareNativeLibs`), resources (`resources/`), and `NativeCore.kt` reside entirely within `:shared`, leaving `:app` with only the startup entry point (`Main.kt`) and desktop app packaging configuration.

## User Review Required

> [!NOTE]
> - **Native Build Tasks Relocation**: The Cargo `Exec` task (`buildNativeCore`), library copying tasks, and `resources/` directory will be moved from `/app` to `/shared`.
> - **`:shared` Gradle Build**: `shared/build.gradle.kts` will contain both Compose dependencies and the JNI Rust build/copy tasks.
> - **`:app` Gradle Build**: `app/build.gradle.kts` will be stripped of Cargo execution tasks, retaining only `implementation(project(":shared"))` and Compose Desktop application packaging.

## Proposed Changes

### 1. File & Directory Relocation
- Move `app/resources/` -> `shared/resources/`.

### 2. Gradle Configuration Updates
#### [MODIFY] [build.gradle.kts](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/shared/build.gradle.kts)
- Add Cargo build tasks (`buildNativeCore`, `copyNativeLibs`, `copyResourcesNativeLibs`, `prepareNativeLibs`), `JavaExec` native system properties, and `appResourcesRootDir` configuration.

#### [MODIFY] [build.gradle.kts](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/app/build.gradle.kts)
- Remove all Cargo build tasks and native library configuration, keeping only `implementation(project(":shared"))` and basic compose desktop extension.

## Verification Plan

### Automated Tests
- Gradle Kotlin compilation: `./gradlew :app:compileKotlin`
- Native libs preparation: `./gradlew :app:prepareNativeLibs` or `:shared:prepareNativeLibs`
- Rust workspace build: `cargo build --workspace`
