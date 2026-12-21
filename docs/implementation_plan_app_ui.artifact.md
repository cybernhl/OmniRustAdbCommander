# Split app-ui into shared UI and app runner

Decompose the legacy `app-ui` Rust crate into two distinct parts:
1. **`shared`** (Rust library crate): Contains the egui UI components, panes, dialogs, and styling logic.
2. **`app-runner`** (Rust binary crate): Located at the root workspace level (or dedicated folder), acting as the native egui app runner that depends on `shared`.

## User Review Feedback & Refinement

> [!NOTE]
> **Regarding `/app` vs Rust Crate**:
> As you correctly noted, Gradle (Kotlin/Compose build system) does not compile `.rs` files. Mixing Cargo files inside the Kotlin Compose `/app` directory can cause confusion between Gradle and Cargo build scopes.
> Therefore, we recommend keeping `/app` strictly for the Jetpack Compose Desktop application (Kotlin), and defining the Rust egui runner as a clean root-level Cargo binary crate (e.g., `app-runner` or `app-bin`), while the UI components reside in `shared`. This cleanly separates Gradle and Cargo responsibilities.

## Proposed Changes

### Workspace & Crate Structure

#### [NEW] [Cargo.toml](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/shared/Cargo.toml)
- Shared library crate (`shared`) containing egui UI components and state logic.

#### [NEW] [lib.rs](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/shared/src/lib.rs)
- Export shared egui UI modules, pane states, and app UI definitions.

---

#### [NEW] [Cargo.toml](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/app-runner/Cargo.toml)
- Binary app crate (`app-runner`), depending on `shared` and core backend crates.

#### [NEW] [main.rs](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/app-runner/src/main.rs)
- Entry point for the legacy Rust egui application runner.

---

#### [MODIFY] [Cargo.toml](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/Cargo.toml)
- Update workspace members: replace `"app-ui"` with `"shared"` and `"app-runner"`.

---

#### [DELETE] [app-ui/](file:///Users/neo.chang/Documents/AndroidStudioProjects/OmniRustAdbCommander/app-ui/)
- Remove the old monolithic `app-ui` folder.

## Verification Plan

### Automated Tests
- Build Rust workspace: `cargo build --workspace`
- Run Rust tests: `cargo test --workspace`
- Build Kotlin Compose app: `./gradlew :app:compileKotlin`
