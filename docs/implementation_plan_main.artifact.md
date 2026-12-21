# Refactor Main.kt into Modular Architecture

Decompose the monolithic `Main.kt` (2,164 lines) in `desktopApp/src/main/kotlin/idv/neo/commander/` into dedicated, single-responsibility files grouped logically by component layer (Theme, UI Components, Dialogs, Utilities, App View).

## User Review Required

> [!NOTE]
> All new files will be created under `desktopApp/src/main/kotlin/idv/neo/commander/`.
> Subpackages (`theme`, `ui`, `ui.dialogs`, `utils`) will be used to keep code structured, and proper imports will be maintained.
> No breaking changes to existing features or JNI native interaction.

## Proposed Changes

### `desktopApp` Module (`idv.neo.commander`)

---

#### [NEW] [Theme.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/theme/Theme.kt)
- Move `CommanderColors`, `Theme` enum, theme presets (`ClassicTheme`, `MidnightTheme`, `HighContrastTheme`), and `LocalCommanderColors` CompositionLocal definition.

---

#### [NEW] [FileUtils.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/utils/FileUtils.kt)
- Move local filesystem helper functions (`kotlinLocalRoots`, `kotlinListLocalDir`, `kotlinCopyLocal`, `copyRecursivelyLocal`).
- Move file formatting utilities (`formatSize`, `formatDate`, `splitExt`, `attrText`, `tcPath`, `tcPathMask`, `rootLabel`, `grouped`).

---

#### [NEW] [CommonDialog.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/dialogs/CommonDialog.kt)
- Move reusable dialog wrapper components (`DialogScrim`, `DialogButton`).

#### [NEW] [MkdirDialog.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/dialogs/MkdirDialog.kt)
- Move `MkdirDialog` composable.

#### [NEW] [RenameDialog.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/dialogs/RenameDialog.kt)
- Move `RenameDialog` composable.

#### [NEW] [DeleteDialog.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/dialogs/DeleteDialog.kt)
- Move `DeleteDialog` composable.

---

#### [NEW] [ContextMenu.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/ContextMenu.kt)
- Move `ContextAction` enum, `Modifier.onSecondaryClick` extension function, and `ContextMenuOverlay` composable.

#### [NEW] [DriveBar.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/DriveBar.kt)
- Move `PaneDriveBar` composable and `Chip` component.

#### [NEW] [TopBar.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/TopBar.kt)
- Move `MenuBar`, `ToolBar`, and `CommandLine` composables.

#### [NEW] [FilePane.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/FilePane.kt)
- Move `FilePane` dual-pane browser column UI composable and `ColumnDivider`.

#### [NEW] [QueueWindow.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/QueueWindow.kt)
- Move `QueueFloatingWindow` composable and `QueueTaskRow`.

#### [NEW] [FKeyBar.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/FKeyBar.kt)
- Move `FKeyBar` composable (F3~F8 action buttons).

---

#### [NEW] [CommanderApp.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/ui/CommanderApp.kt)
- Move `PaneState`, `Geometry`, `WindowActions`, `Modifiers` helper classes, and `CommanderApp` top-level container composable.

---

#### [MODIFY] [Main.kt](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/desktopApp/src/main/kotlin/idv/neo/commander/Main.kt)
- Keep only entry point `main()` function and Compose Desktop `application { Window { ... } }` setup.

---

## Verification Plan

### Automated Tests
- Run Gradle Kotlin compilation: `./gradlew :desktopApp:compileKotlin`
- Run Rust & Native build: `./gradlew :desktopApp:prepareNativeLibs`

### Manual Verification
- Launch application via `./gradlew :desktopApp:run` to confirm UI renders correctly, dual-pane navigation works, themes switch, and dialogs function as expected.
