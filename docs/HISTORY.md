# 開發歷程（Development History）

本文件記錄 OmniRustAdbCommander 從發想到驗收完成的完整歷程。
專案於 2026-12-26 驗收測試通過，全部完成結案。

## 1. 發源

起點是分段開發時與 Gemini 討論的發想「Rust 打造 ADB Total Commander 外掛」
（分享連結：https://share.gemini.google/kMdRY90J2F7E）。當時的問題意識：

- ADB 是否完整開源（AOSP `packages/modules/adb`，Apache-2.0），社群是否有 Rust 實作
  （radb、adb_client 等）。
- 能否以 Rust `cdylib` 匯出 C ABI，實作 Total Commander 的 WFX 檔案系統外掛介面，
  做成 Windows DLL 由 TC 載入。
- 想要一個簡易 ADB 檔案總管：檔案清單、多選批次 push/pull、佇列依序執行、
  傳輸後可選擇刪除來源檔、push 後觸發 Android media scan、資料夾篩選顯示。
- 當時建議的技術棧：Slint 或 Tauri 做 UI、Tokio 處理非同步佇列、
  radb 或 ADB server socket 做傳輸底層。

實際開發時思維逐步變動：UI 先後走過 egui 原型、Compose Desktop，
最後回到全 Rust egui；傳輸底層定案用自有 Rust crate `radb`；
佇列與傳輸行為則以 Total Commander 實機操作影片逐項對照定案（見第 5 節）。

## 2. 雙產品決策

專案定案為雙產品、共用同一 Rust 核心：

1. **獨立桌面版**：Total Commander 風格雙窗格檔案管理器，本機磁碟與 ADB 裝置
   都能在磁碟下拉選單切換。先以 Compose Multiplatform Desktop 實作，
   後因 Compose+JRE 體積占比太大，再做全 Rust egui 版並存。
2. **TC WFX plugin**（`tc-wfx`）：讓 Total Commander 本身把 Android 裝置當成
   網路芳鄰下的一個檔案系統（根目錄名 `External Android Device`），
   沿用 TC 自己的窗格、佇列與進度對話框。WFX 規格上外掛只能掛在
   網路芳鄰、不能進磁碟下拉選單，這是平台限制。

另有 `commander-cli` 作為核心邊界的第二消費者（headless 驗證）。

## 3. 核心架構：commander-core 邊界

UI 可抽換的前提是邊界乾淨：

- `commander-core`：純 Rust、零 UI 相依。邊界為 **Command 進、Event 出、
  State snapshot**，不洩漏 async runtime；焦點/捲動/主題/動畫等 UI 狀態留在各殼層。
- Compose 版經 `commander-jni`（JSON over JNI）接核心；
  Rust egui 版與 WFX 直接 depend 核心。
- 後端抽象 `Backend` trait（list/stat/mkdir/delete/rename/download/upload
  含 progress sink 與取消）：本機走 `std::fs` 分塊拷貝，ADB 走 radb blocking API。
- 佇列：單一 worker FIFO 依序執行，pause/resume、per-task 取消、
  Local↔Local/Adb 路由、Adb↔Adb 經暫存檔中繼、資料夾遞迴展開
  （mkdir 先於子項、move 後刪來源目錄）。
- 裝置熱插拔：背景 watcher 輪詢 `list_devices()`，變化時發 `DevicesChanged`；
  裝置槽只在插上時出現，可手動重新整理與重啟 ADB server。
- 資料夾結構：`app/` 是入口與打包殼，UI 做成 library 放 `shared/`，
  核心層獨立；Compose 走 Gradle、Rust 走 Cargo，編譯互不影響。

## 4. radb progress callback 與 review 修正

傳輸進度需要底層支援，radb 因此新增：

- `TransferProgress { transferred, total }` 與 progress callback：
  起始回報 0、之後每 64 KiB chunk 回報；callback 回傳 false 即取消，
  錯誤為 `AdbError::Cancelled { transferred }`。async 與 blocking 兩邊都有
  `push/pull_with_progress`，push total 取檔案 metadata、pull total 取 STAT。
- 一次 PR review 後的重要修正：
  - 移除無條件 30 秒 socket timeout（會打斷 shell/logcat 等長連線與慢指令），
    改為 opt-in 的 `with_transfer_io_timeout`，只套用 sync push/pull 傳輸；
    本專案在 core 明確 opt-in 30 秒，避免傳輸卡死鎖住來源檔。
  - 取消在 `transferred == 0` 時不送 SEND frame，不在裝置端建立/截斷檔案。
  - pull 的 STAT total 只採計一般檔案（symlink 的 lstat 大小是路徑長度）；
    並註明 STAT v1 32-bit 大小對 ≥4 GiB 檔案會截斷。
  - 公開 callback 改 `impl FnMut`（blocking 不要求 `Send`），
    `push_with_mode_and_progress` 公開，文件補齊部分檔案與 100% 回報時機。

## 5. TC 行為規格（實機影片對照定案）

UI 與行為以 Total Commander 實機操作影片逐項對照，目標至少八成類似。
確認下來的規格（Compose 版與 Rust 版共用）：

- **BTM 是一個視窗**：Background Transfer Manager 上半是目前檔案進度
  （檔名、進度條、速度、剩餘時間、百分比），下半是佇列清單
  （`copy:`/`move:` 行），底部 `+`/`-`/暫停/速度限制，標題列顯示目前任務名。
  可拖曳移動、可拉大縮小、可隱藏叫回。
- **`+` 是加任務選單**（添加選定項目複製/移動），**`-` 是移除選定任務**；
  不是排序。
- **排序＝放入任務的時間**：一次選多個檔案/資料夾整批排入，
  依選取時記錄的順序，不重新排序。
- **任何時間都可以追加任務到佇列**（傳輸中、暫停中皆可）；
  暫停中追加不自動開始。
- **暫停是佇列層級且真的停住**：傳輸中按暫停在 chunk 邊界阻塞等待，
  目前檔案停住、後續任務不啟動，續傳才繼續；本機與 ADB 傳輸共用此路徑，
  不丟資料、不鎖檔案。取消/關閉會喚醒等待。
- **前景/後台兩種進度形態**：F5/F6 按確定是前景進度對話框
  （雙進度條：目前檔案＋整體、檔案數、MB 數、暫停/取消/後台），
  按後台縮成小浮動視窗（標題帶百分比、單進度條、暫停鈕），完成自動消失；
  F2 隊列進 BTM。
- **完成自動從清單移除**，不留已完成等清除；失敗離開清單並顯示錯誤提示。
- **取消跳「用戶中止！」確認**，確定後才停止並移除。
- F5/F6 對話框：目的路徑可編輯、檔案類型過濾、確定/F2 隊列/資料夾目錄/
  取消/選項（覆蓋政策）；覆蓋確認對話框顯示來源與目的大小/日期對照，
  替換/全部替換/跳過/全部跳過/取消/重新命名/附加（附加限本機對本機）。
- 對 ADB 裝置的 F5 是簡化「上傳」對話框（無 F2 隊列），進度對話框與本機相同。
- 刪除流程：確認對話框列名稱 → 非空資料夾再問（刪除/全部刪除/跳過/取消）
  → 進度對話框可送後台。
- 選取進佇列後自動清除；多選 Ctrl/Shift/Ctrl+A 記錄選取順序；
  拖放放開複製、Shift 移動；右鍵選單含添加到傳輸佇列。
- TC 經典佈局：選單列、工具列、雙窗格（磁碟下拉含標籤與可用空間、
  路徑列、Name/Ext/Size/Date/Attr 五欄分隔、`[資料夾]`、`<DIR>`、
  窗格狀態列）、命令列、F3–F8/Alt+F4 列、三主題可切換。

WFX plugin 的關鍵教訓：`pluginst.inf` 的 `file=` 永遠寫 32-bit 名
（`OmniAdb.wfx`），TC 會自己加 `64`；寫成 `.wfx64` 會檔案複製了但外掛沒註冊。
另外需實作 `FsGetBackgroundFlags`（BG_DOWNLOAD|BG_UPLOAD）F2 隊列才可用，
空目錄要 `SetLastError(ERROR_NO_MORE_FILES)`，啟動 ADB server 要隱藏主控台視窗。

## 6. 三版體積對照

| 版本 | Windows | Linux | 說明 |
|---|---|---|---|
| Compose Desktop | 約 57.9 MB | 約 64.4 MB | 含 JRE runtime 的 app image |
| 全 Rust egui | 約 2.1 MB | 約 4.0 MB | 單檔 exe，strip/LTO |
| TC WFX plugin | 約 218 KB | — | `OmniAdb-wfx64` zip，TC 雙擊自動安裝 |

Compose 版體積占比過大是做全 Rust 版的直接原因；兩版 CI 同時產出並存，
artifact 分別命名 `OmniCommander-compose-{windows,linux,macos}` 與
`OmniCommander-rust-{windows,linux,macos}`。

Rust UI 版面曾崩壞（雙窗格壓成一條線），根因是 egui `allocate_ui`
繼承父層橫向 layout；改為每窗格獨立子 Ui（`Layout::top_down` 佔滿半邊）
後修復，並加 headless layout 回歸測試。框架評估保留 egui：
Slint 帶 runtime 與編譯器、iced 走 wgpu 體積較大、floem 較年輕，
換框架解決不了 layout 用法錯誤。

## 7. CI 與驗證

- GitHub Actions 同時產出 Compose 版與 Rust 版（三平台），
  另有 rust-core（fmt/clippy/test）、compose-desktop、jni-smoke、
  wfx-windows 等 job；CI 不遮失敗，綠必須是真綠。
- macOS runner 供給排隊曾多次讓 job 拿不到機器（`macos-14` 標籤已退役，
  改 `macos-15` 後可跑），屬基礎設施問題而非程式碼。
  CI 產出的 macOS app 未簽章/未公證，下載後會被 Gatekeeper 擋
  （「已損毀，無法打開」）；本機 clone 編譯運行正常。
- `ui-screenshot` job：Linux runner 用 Xvfb 虛擬顯示＋openbox
  實際啟動 Rust 版截圖驗證畫面（需補 `libxkbcommon-x11`，否則啟動 panic），
  截圖推到 `ci-screenshots` 分支判讀：雙窗格佔滿、五欄分隔、清單與
  狀態列依序排列、繁中正常。

## 8. 驗收結案

- WFX plugin 在真 TC＋真裝置驗證：網路芳鄰入口、裝置目錄瀏覽、
  上傳進度對話框皆正常。
- Compose 版 Windows 實跑順暢，UI 與行為照 TC 影片規格定案。
- 全 Rust egui 版 CI 截圖驗證畫面正常，單檔幾 MB 達成。
- 2026-12-26 使用者驗收測試通過，整個專案全部完成。
  後續只保留 git 紀錄與本文件，本地工作副本刪除。

已知未盡事項（結案時狀態）：F3/F4 與多數選單項目未實作（有提示）；
日期顯示固定 UTC+8；選取色用主題底色非 TC 紅字；
資料夾內部同名檔案直接覆蓋、不逐一詢問；macOS 打包簽章/公證未處理；
把 Google ADB 本體編進 radb 免裝 adb.exe 的構想未實作
（radb 是 client/protocol 層，server 仍需 adb binary 啟動）。

## 9. 結案後新批：MTP/WPD 雙吃（2026-12-26 起）

結案當晚使用者提出：ADB 需要開發者模式，沒開除錯時手機走 MTP，
而 TC 內建 MTP 入口是 Windows Shell 虛擬資料夾（OLE2），
整批空間預檢＋C 槽 Temp 暫存副本（Microsoft KB914088）造成
「剩 20 GB、傳 19 GB」誤判容量不足、F2 佇列不可用。
定案修正：WFX 與獨立版直走 WPD（Windows Portable Devices），
逐 chunk 串流、逐檔查空間，不經 Shell 層。
完整規格見 [docs/MTP-SPEC.md](MTP-SPEC.md)。

參考來源（寫明參考了什麼）：

- MediaAudio2（Ghisler 本人寫的 WFX plugin，BSD-style 授權附原始碼，
  https://plugins.ghisler.com/fsplugins/wpdplug.zip ，
  論壇帖 https://www.ghisler.ch/board/viewtopic.php?p=237326 ）：
  移植其 WPD 呼叫邏輯到 Rust，不直接複製 C++ 程式碼。
- Mobile Devices plugin（閉源 freeware，
  https://totalcmd.net/plugins/MobileDevices ）：
  只當行為基準對照（列目錄速度、背景複製、取消手感），不抄碼。

ADB vs MTP/WPD 比對（速度為公開實測、非自測）：

| 面向 | ADB | MTP/WPD |
|---|---|---|
| 前置條件 | 開發者模式＋USB 偵錯授權 | 手機選「檔案傳輸」即可 |
| 寫入/讀取速度 | 約 2.6× / 1.7×（公開 benchmark） | 每檔一輪協商，小檔多時慢 |
| 列目錄 | 快 2.8–5×（公開實測） | 物件屬性逐一查詢，媒體夾慢 |
| 修改時間 | 真實 mtime 雙向保留 | 上傳後多半變複製當下 |
| 目錄存取 | Android/data 可進 | 受 scoped storage 限制 |

速度來源：https://github.com/vmurin/adb-wfx-plugin （寫入 2.6×、
讀取 1.7×）、https://github.com/gelenmedya/rustyfiles/issues/1677
（列目錄 2.8–5.2×）。皆為他人公開實測，本專案真機自測待補。

策略定案：有 ADB 用 ADB（快且功能全），WPD 免除錯保底；
同機雙開時裝置列並列標示來源、預設 ADB、可手動切；
ADB 未授權/離線自動退 WPD；傳輸中斷不自動換路徑續傳。
平台順序：Windows WPD 先做（WFX 雙吃＋Rust 版），
Compose 之後經 JNI 跟上；Mac MTP（libmtp＋ptpcamerad＋簽章）
與 Linux MTP（系統已有 gvfs/libmtp）暫緩。
