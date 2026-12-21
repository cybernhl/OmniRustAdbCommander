# Implementation Plan: Compose App Refactoring (:shared and :app)

Refactor the Kotlin/Compose application (`/app`) by decoupling all UI components, dialogs, themes, models, client logic, utilities, and JNI bridge (`NativeCore.kt`) into a dedicated Gradle subproject `:shared` (`/shared`), leaving `:app` with only the application startup entry point (`Main.kt`).
