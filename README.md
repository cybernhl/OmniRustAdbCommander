# OmniRustAdbCommander

[English](#english) | [繁體中文](#繁體中文) | [简体中文](#简体中文)

開發歷程（Development History）：[docs/HISTORY.md](docs/HISTORY.md)

MTP/WPD 支援規格（ADB vs MTP 比對、參考來源、選擇策略）：[docs/MTP-SPEC.md](docs/MTP-SPEC.md)

---

## English

A high-performance, dual-pane desktop file manager designed for seamless file operations between local file systems and Android devices via a pluggable ADB backend.

### Project Evolution & Architecture

#### Phase 1: Pure Rust Prototype (Origin)
The project originally started as a pure Rust desktop application using **`egui` (via `eframe`)** (`app-ui`). It established the core Virtual File System (VFS) layer, async task queue, and pure Rust ADB protocol (`radb`).

#### Phase 2: Compose Multiplatform Desktop + Rust Core (Current)
To deliver a modern, highly customizable, native-feeling Total Commander dual-pane user interface with advanced windowing and themes, the UI layer evolved into **Jetpack Compose Multiplatform Desktop (Kotlin/JVM)** (`app`). 

The core domain logic remains powered by high-performance Rust through a low-overhead JNI bridge:
- **Frontend (UI)**: Kotlin / Compose Multiplatform Desktop (`app`) — Total Commander dual pane, themes (Retro Classic, Midnight Modern, High-Contrast Dark), hotkey navigation, and interactive task queue status.
- **JNI Bridge**: `commander-jni` (Rust `cdylib`) — High-efficiency JSON IPC linking Kotlin Compose UI and Rust core.
- **Core Engine**: `commander-core` (Rust) — Session management, async file task queues, background workers, and filesystem abstractions.
- **ADB Protocol**: `radb` — Pure Rust ADB client library supporting `tokio_async` and blocking ADB protocols.
- **Plugins & Tools**: `tc-wfx` (Total Commander WFX File System Plugin) & `commander-cli` (Rust CLI tool).

### Key Features
- **Total Commander-style Dual Pane**: Independent file browsers, path breadcrumbs, drive & ADB device switchers, keyboard shortcuts (F3 View, F4 Edit, F5 Copy, F6 Move, F7 Mkdir, F8 Delete, Space/Insert selection).
- **Asynchronous Task Queue**: High-stability background processing for batch file transfers (Copy, Move, Push, Pull, Delete) without UI freezing.
- **Multi-Theme Support**: Built-in Retro Classic (TC blue/cyan), Midnight Modern, and High-Contrast Dark themes.
- **Cross-Platform**: Native executable packages for macOS (DMG/App), Windows (EXE/MSI), and Linux (Deb).

### Tech Stack
- **UI Framework**: Jetpack Compose Multiplatform Desktop (Kotlin/JVM) *(Legacy prototype: Rust `egui`/`eframe`)*
- **Core Engine**: Rust (`commander-core`)
- **IPC Layer**: Rust JNI (`commander-jni`)
- **ADB Protocol**: `radb` (Pure Rust ADB library)
- **Async Runtime**: Rust `tokio` & Kotlin Coroutines
- **Build System**: Gradle 9+ & Cargo

### How to Build & Run

#### Prerequisites
- JDK 17 or higher
- Rust toolchain (`cargo`, `rustc`)

#### Run Desktop Application
```bash
# Build native JNI library and launch Compose Desktop UI
./gradlew :app:run
```

#### Run Rust Unit Tests
```bash
cargo test --workspace
```

#### Package Executable / Installer
```bash
# Generate standalone application package
./gradlew :app:createDistributable

# Package platform installer (DMG on macOS, EXE/MSI on Windows, DEB on Linux)
./gradlew :app:packageDmg     # macOS
./gradlew :app:packageExe     # Windows
```

---

## 繁體中文

基於 **Compose Multiplatform Desktop** 與 **Rust** 開發的高效能雙面板桌面檔案管理器，專為本地檔案系統與 Android 裝置之間的無縫檔案操作設計。

### 專案沿革與架構演進

#### 第一階段：純 Rust 原型（初始階段）
本專案最初完全基於 Rust 開發，採用 **`egui` (透過 `eframe`)** 打造 UI 介面 (`app-ui`)。在該階段奠定了虛擬檔案系統 (VFS) 抽象層、非同步任務佇列核心以及純 Rust 的 ADB 通訊庫 (`radb`)。

#### 第二階段：Compose Multiplatform Desktop + Rust 核心（現階段）
為提供更豐富、彈性且高客製化的 Total Commander 雙面板桌面體驗，前端 UI 演進升級為 **Jetpack Compose Multiplatform Desktop (Kotlin/JVM)** (`app`)。

核心 Domain 邏輯與檔案系統處理仍由高效能的 Rust 驅動，雙方透過高效率的 JNI 介面進行通訊：
- **前端介面 (UI)**：Kotlin / Compose Multiplatform Desktop (`app`) — 經典雙面板、三套配色主題（復古經典、深夜現代、高對比暗色）、快捷鍵操作與任務佇列狀態視窗。
- **JNI 橋接層**：`commander-jni` (Rust `cdylib`) — 以 JSON IPC 進行 Kotlin Compose UI 與 Rust 核心的高效通訊。
- **核心引擎**：`commander-core` (Rust) — 管理 Session、非同步檔案任務佇列、背景 Worker 與檔案系統抽象層。
- **ADB 協議**：`radb` — 純 Rust 實現的 ADB 協議庫，支援 `tokio_async` 與 Blocking 傳輸模式。
- **擴充套件與工具**：`tc-wfx` (Total Commander WFX 檔案系統外掛) 與 `commander-cli` (Rust 命令列工具)。

### 核心特性
- **致敬經典的雙面板介面**：左右獨立檔案列表、路徑導航、磁碟與 ADB 裝置切換器，完整支援 F 鍵快捷鍵（F3 檢視、F4 編輯、F5 複製、F6 移動、F7 新建資料夾、F8 刪除、Space/Insert 選取）。
- **非同步任務佇列**：背景傳輸處理系統，支援批次檔案傳輸（複製、移動、上送、下載、刪除），確保 UI 流暢不卡死。
- **多配色主題**：內建經典藍綠 TC 主題、現代暗色與高對比主題。
- **跨平台原生體驗**：支援 macOS (DMG/App)、Windows (EXE/MSI) 與 Linux (Deb)。

### 技術棧
- **UI 框架**：Jetpack Compose Multiplatform Desktop (Kotlin/JVM) *(早期原型：Rust `egui`/`eframe`)*
- **核心邏輯**：Rust (`commander-core`)
- **JNI 橋接**：Rust (`commander-jni`)
- **ADB 協議**：`radb` (純 Rust ADB 庫)
- **非同步運行時**：Rust `tokio` 與 Kotlin Coroutines
- **建置工具**：Gradle 9+ 與 Cargo

### 建置與執行

#### 事前準備
- JDK 17 或以上
- Rust 工具鏈 (`cargo`, `rustc`)

#### 執行桌面應用程式
```bash
# 自動建置 Rust Native JNI 動態庫並啟動 Compose Desktop 介面
./gradlew :app:run
```

#### 執行 Rust 單元測試
```bash
cargo test --workspace
```

#### 打包可執行檔 / 安裝包
```bash
# 建立可獨立執行的軟體包
./gradlew :app:createDistributable

# 打包平台安裝檔 (macOS DMG, Windows EXE/MSI, Linux DEB)
./gradlew :app:packageDmg     # macOS
./gradlew :app:packageExe     # Windows
```

---

## 简体中文

基于 **Compose Multiplatform Desktop** 与 **Rust** 开发的高效能双面板桌面文件管理器，专为本地文件系统与 Android 设备之间的无缝文件操作设计。

### 项目沿革与架构演进

#### 第一阶段：纯 Rust 原型（初始阶段）
本项目最初完全基于 Rust 开发，采用 **`egui` (通过 `eframe`)** 打造 UI 界面 (`app-ui`)。在该阶段奠定了虚拟文件系统 (VFS) 抽象层、异步任务队列核心以及纯 Rust 的 ADB 通讯库 (`radb`)。

#### 第二阶段：Compose Multiplatform Desktop + Rust 核心（现阶段）
为提供更丰富、灵活且高定制化的 Total Commander 双面板桌面体验，前端 UI 演进升级为 **Jetpack Compose Multiplatform Desktop (Kotlin/JVM)** (`app`)。

核心 Domain 逻辑与文件系统处理仍由高性能的 Rust 驱动，双方通过高效的 JNI 接口进行通讯：
- **前端界面 (UI)**：Kotlin / Compose Multiplatform Desktop (`app`) — 经典双面板、三套配色主题（复古经典、深夜现代、高对比暗色）、快捷键操作与任务队列状态窗口。
- **JNI 桥接层**：`commander-jni` (Rust `cdylib`) — 以 JSON IPC 进行 Kotlin Compose UI 与 Rust 核心的高效通讯。
- **核心引擎**：`commander-core` (Rust) — 管理 Session、异步文件任务队列、后台 Worker 与文件系统抽象层。
- **ADB 协议**：`radb` — 纯 Rust 实现的 ADB 协议库，支持 `tokio_async` 与 Blocking 传输模式。
- **扩展插件与工具**：`tc-wfx` (Total Commander WFX 文件系统插件) 与 `commander-cli` (Rust 命令行工具)。

### 核心特性
- **经典双面板界面**：左右独立文件列表、路径导航、磁盘与 ADB 设备切换器，完整支持 F 键快捷键（F3 查看、F4 编辑、F5 复制、F6 移动、F7 新建文件夹、F8 删除、Space/Insert 选取）。
- **异步任务队列**：后台传输处理系统，支持批量文件传输（复制、移动、上传、下载、删除），确保 UI 流畅不卡死。
- **多配色主题**：内置经典蓝绿 TC 主题、现代暗色与高对比主题。
- **跨平台原生体验**：支持 macOS (DMG/App)、Windows (EXE/MSI) 与 Linux (Deb)。

### 技术栈
- **UI 框架**：Jetpack Compose Multiplatform Desktop (Kotlin/JVM) *(早期原型：Rust `egui`/`eframe`)*
- **核心逻辑**：Rust (`commander-core`)
- **JNI 桥接**：Rust (`commander-jni`)
- **ADB 协议**：`radb` (纯 Rust ADB 库)
- **异步运行时**：Rust `tokio` 与 Kotlin Coroutines
- **构建工具**：Gradle 9+ 与 Cargo

### 构建与运行

#### 事前准备
- JDK 17 或以上
- Rust 工具链 (`cargo`, `rustc`)

#### 运行桌面应用程序
```bash
# 自动构建 Rust Native JNI 动态库并启动 Compose Desktop 界面
./gradlew :app:run
```

#### 运行 Rust 单元测试
```bash
cargo test --workspace
```

#### 打包可执行文件 / 安装包
```bash
# 创建可独立运行的软件包
./gradlew :app:createDistributable

# 打包平台安装包 (macOS DMG, Windows EXE/MSI, Linux DEB)
./gradlew :app:packageDmg     # macOS
./gradlew :app:packageExe     # Windows
```
