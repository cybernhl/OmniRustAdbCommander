# Refactor CoreClient.kt according to Option A

Decompose `CoreClient.kt` (451 lines) in `desktopApp/src/main/kotlin/idv/neo/commander/` into dedicated `model` and `client` packages for data models, JSON parsers, and client engine.

## User Review Required

> [!NOTE]
> - New data models will be located in package `idv.neo.commander.model`.
> - Core JSON parsing and client engine will be in package `idv.neo.commander.client`.
> - UI and utility components using these models will import `idv.neo.commander.model.*` and `idv.neo.commander.client.*`.
> - No functional logic changes will be introduced; this is a pure structural refactoring.

## Proposed Changes

### `desktopApp` Module (`idv.neo.commander`)

---

#### [NEW] [Location.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/model/Location.kt)
- Move `Endpoint` (Local, Adb) sealed interface.
- Move `Location` data class and path manipulation methods (`join`, `parent`, `display`, `home`, `local`, `adb`).

#### [NEW] [FileModels.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/model/FileModels.kt)
- Move `FileEntryUi` and `DeviceInfoUi` data classes.

#### [NEW] [TaskModels.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/model/TaskModels.kt)
- Move `TaskKindUi`, `TaskStatusUi`, and `TaskUi` data classes.

#### [NEW] [CoreEvent.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/model/CoreEvent.kt)
- Move `CoreEvent` sealed interface and event variants (`DevicesChanged`, `TaskQueued`, `TaskStarted`, `TaskProgress`, `TaskFinished`, `TaskFailed`, `TaskCancelled`, `QueuePaused`, `QueueResumed`).

---

#### [NEW] [CoreParser.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/client/CoreParser.kt)
- Move JSON parsing functions (`unwrapOk`, `parseEndpoint`, `parseLocation`, `Location.toJson()`, `parseFileEntry`, `parseDevice`, `parseTaskKind`, `parseTaskStatus`, `parseTask`, `parseEvent`).

#### [MODIFY] [CoreClient.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/client/CoreClient.kt)
- Relocate to package `idv.neo.commander.client`.
- Retain `CoreClient` class, `pollLoop`, StateFlow/SharedFlow streams, and JNI native invocation wrappers.

---

#### [MODIFY] [AppState.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/AppState.kt)
#### [MODIFY] [FileUtils.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/utils/FileUtils.kt)
#### [MODIFY] [CommanderApp.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/CommanderApp.kt)
#### [MODIFY] [FilePane.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/FilePane.kt)
#### [MODIFY] [DriveBar.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/DriveBar.kt)
#### [MODIFY] [QueueWindow.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/QueueWindow.kt)
#### [MODIFY] [MkdirDialog.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/dialogs/MkdirDialog.kt)
- Update imports to `idv.neo.commander.model.*` and `idv.neo.commander.client.*`.

---

## Verification Plan

### Automated Tests
- Run Gradle Kotlin compilation: `./gradlew :desktopApp:compileKotlin`
- Run Rust & Native build: `./gradlew :desktopApp:prepareNativeLibs`

### Manual Verification
- Run desktop app `./gradlew :desktopApp:run` to confirm initialization, directory listing, JNI event polling, and task status updates function properly.
