# MTP/WPD 支援規格（WFX 雙吃 + Rust 版 Windows）

狀態：2026-12-26 定案，第一批實作中。
範圍：WFX plugin 根目錄同時列 ADB 與 MTP 裝置；獨立版先做 Windows + Rust 版，
Compose 版之後經 JNI 跟上；Mac/Linux MTP 暫緩（見「平台」）。

## 1. 問題

ADB 需要開發者模式 + USB 偵錯授權。沒開除錯的手機在 Windows 上走
MTP（Media Transfer Protocol），而 Total Commander 內建的 MTP 入口
（磁碟下拉裡的手機）是 Windows Shell 虛擬資料夾（OLE2），與檔案總管
同一套行為：

- 複製前對**整批**檔案做空間預檢，加上 MTP 元件會在系統分割區
  Temp 目錄建暫存副本（Microsoft KB914088 明載此行為），造成
  「剩 20 GB、傳 19 GB」被誤判容量不足，必須分批才傳得過去。
- F2 背景傳輸佇列（Background Transfer Manager）與同步目錄不可用；
  Ghisler 本人回覆：內建 MTP 是虛擬資料夾，Windows 只給非常有限的存取，
  要用 MediaAudio2 plugin 走低階 MTP 函數或用 ADB plugin。

修正方向：不走 Shell 層，WFX plugin 與獨立版直接呼叫
WPD（Windows Portable Devices）API，逐檔串流、逐檔檢查空間，
佇列由我們自己的 core（獨立版）或 TC（WFX）管理。

## 2. 參考來源

實作前研究過的既有方案，寫明參考了什麼、沒參考什麼：

| 來源 | 授權/形態 | 參考方式 |
|---|---|---|
| MediaAudio2（Windows Media Audio 2，Christian Ghisler 本人寫的 WFX plugin，v1.2，2013） https://plugins.ghisler.com/fsplugins/wpdplug.zip ，論壇原始帖 https://www.ghisler.ch/board/viewtopic.php?p=237326 | BSD-style 授權，附完整原始碼 | 移植其 WPD 呼叫邏輯（裝置列舉、物件列舉、屬性讀取、上傳前先宣告檔案大小）到 Rust；不直接複製 C++ 程式碼 |
| Mobile Devices plugin（第三方，2026 年仍更新，宣稱背景 F5/F6 複製、快速列目錄） https://totalcmd.net/plugins/MobileDevices | 閉源 freeware | 只當行為基準（列目錄速度、背景複製、取消手感）對照，不抄程式碼 |
| Microsoft WPD API 文件（IPortableDeviceContent::CreateObjectWithPropertiesAndData 等） https://learn.microsoft.com/en-us/windows/win32/wpd_sdk/transferring-an-image-or-music-file-to-the-device | 官方文件 | API 契約依據 |

## 3. ADB vs MTP/WPD 比對

| 面向 | ADB（radb） | MTP/WPD |
|---|---|---|
| 前置條件 | 開發者模式 + USB 偵錯 + RSA 授權 | 手機選「檔案傳輸」即可，免除錯 |
| 寫入速度 | 約 MTP 的 2.6 倍（公開實測，非自測，見下） | 每檔一輪協商（SendObjectInfo + SendObject），小檔多時差距大 |
| 讀取速度 | 約 MTP 的 1.7 倍（公開實測，非自測） | 單一超大檔峰值可接近 ADB |
| 列目錄 | 快 2.8–5 倍（公開實測，非自測） | 物件屬性逐一查詢，媒體資料夾尤其慢 |
| 修改時間 | sync 協定帶真實 mtime，雙向保留 | 上傳後多半變成複製當下時間，改不回來 |
| 目錄存取 | Android/data 等目錄可進、可 shell | 受 scoped storage 限制，部分目錄看不到 |
| 暫停 | progress callback 阻塞 chunk 邊界，可靠 | 串流寫入阻塞過久裝置可能逾時，語意見第 6 節 |
| 平台 | 一套協定通吃 Windows/Mac/Linux | 三平台三套實作（見第 7 節） |

速度數字來源（公開 benchmark，**非本專案自測**，真機自測待補）：

- ADB WFX plugin（Double Commander）README 的同批檔案實測：
  寫入約 2.6×、讀取約 1.7×，且波動較小。
  https://github.com/vmurin/adb-wfx-plugin
- Windows 11 + LG V50 的列目錄實測（WPD Shell vs ADB LIS2）：
  DCIM/Camera 2.8×、Download 3.8×、Android/data 5.2×。
  https://github.com/gelenmedya/rustyfiles/issues/1677

結論：**有 ADB 用 ADB，WPD 當備援**。MTP 的價值在免除錯保底，
不是速度。

## 4. 選擇策略（定案）

1. 同一台手機 ADB 與 WPD 都在：裝置列同時出現並標示來源
   （`ADB` / `MTP`），**預設 ADB**，可手動切 MTP。
2. ADB 未授權、離線、或沒開開發者模式：自動退 WPD，不報錯卡住。
3. 傳輸中 ADB 斷線：該檔失敗並進佇列通知，**不自動換 WPD 續傳**
   （兩邊路徑對照不同，硬切容易錯位），由使用者重排。
4. WFX 根目錄同理：ADB 裝置與 MTP 裝置並列，標示來源；
   既有 `[Refresh devices]` / `[Restart ADB server]` 虛擬動作保留。

## 5. 架構

- `commander-core` 新增 `MtpBackend`（`backend.rs` 的 `Backend` trait
  實作），與 `AdbBackend` 同介面：list / stat / mkdir / delete /
  rename / download / upload（progress + cancel）。
  佇列、進度、覆蓋對話框、暫停邏輯全部共用，不另寫一套。
- 模型新增 `Endpoint::Mtp { device_id }`；`DeviceInfo` 新增
  `transport`（`"adb"` / `"mtp"`）與顯示名稱欄位，JSON 向後相容
  （serde default，Compose 本批不改也不會壞）。
- WPD 是 COM API：所有呼叫序列化在**專用 STA 執行緒**上執行
  （WPD 物件不可多執行緒亂碰；Mobile Devices 的「session 跨資料夾
  保持」也是在解這個）。Backend 方法把請求送進該執行緒並等結果，
  對外維持 core 的同步邊界。
- MTP 沒有路徑、只有物件 ID：backend 維護「路徑 ↔ 物件 ID」快取，
  由根（裝置 → 儲存區 → 資料夾）逐層列舉解析；快取失效
  （裝置拔插、外部改名/刪除）時重新解析，解析不到回報錯誤，
  不猜測。
- 上傳：`CreateObjectWithPropertiesAndData` 先宣告名稱/大小/父物件，
  拿 IStream 後逐 chunk 串流寫入，寫完 `Commit`；不建整檔暫存，
  C 槽 Temp 不再是瓶頸。佇列逐檔執行、逐檔以儲存區剩餘空間
  檢查，不做整批預檢——19 GB 批次對 20 GB 剩餘可依序傳完。
- 下載：`IPortableDeviceResources::GetStream` 逐 chunk 讀出寫本地檔。
- 非 Windows 平台：`MtpBackend` 為 stub（回報不支援），
  `cfg(windows)` 隔離，Linux/macOS 編譯不受影響。

## 6. 暫停語意（風險，先講明）

ADB 暫停靠 progress callback 在 chunk 邊界阻塞。MTP 串流寫入
長時間阻塞時，裝置端可能逾時斷線或把物件作廢。第一批先照
callback 阻塞實作，**真機實測後**若逾時，改為「當前檔傳完才停」
或「暫停 = 取消當前檔、佇列保留，續傳重傳該檔」。
此點列入驗收清單，未驗證前不宣稱 MTP 暫停可靠。

## 7. 平台

| 平台 | MTP 實作 | 狀態 |
|---|---|---|
| Windows | WPD COM（系統內建，免打包函式庫） | 第一批 |
| Mac | libmtp 打包 + 處理 ptpcamerad 搶裝置；macOS 無原生 MTP，Google Android File Transfer 已於 2024 年停用且未開源 | 暫緩（Mac 版簽章/公證未解前不做） |
| Linux | libmtp（系統 gvfs/kio 已有 MTP，優先級最低） | 暫緩 |

ADB 三平台不變。

## 8. 已知限制（MTP 本質，修不掉）

- 單檔大於裝置剩餘空間傳不了；物件建立時須先宣告大小。
- 傳輸中斷不能續傳，只能整檔重來；中斷可能在裝置上留下半成品物件。
- 檔名/格式受裝置限制（部分裝置拒絕未知副檔名或特殊字元）。
- 時間戳各家裝置解讀不一（local/UTC），上傳 mtime 多半不保留。
- 各家手機 MTP 實作品質不一（Samsung 尤其出名），列目錄可能卡住；
  WPD 呼叫無可靠逾時機制，卡住時只能拔線重來。

## 9. 批次與驗收

第一批（本批）：

- [ ] 規格文件（本檔）+ HISTORY/README 的 MTP 比對與參考來源
- [ ] core `MtpBackend`：列裝置/目錄、上傳/下載串流（progress/cancel）、
      刪除、建資料夾、改名（WPD 支援範圍內）
- [ ] WFX 根目錄 ADB+MTP 雙列、標示來源、預設 ADB
- [ ] Rust 版裝置下拉加 MTP 裝置
- [ ] CI：Windows 編譯通過、既有 job 不退步、ui-screenshot 正常；
      clippy/test 綠

真機驗收（使用者 Windows 實測，VM 無 Windows/MTP 裝置無法代測）：

- [ ] 沒開除錯的手機：WFX 與 Rust 版都看得到 MTP 裝置、可瀏覽
- [ ] 容量情境：剩餘空間略大於整批檔案時，佇列可一次傳完不誤判
- [ ] 同機雙開：ADB 與 MTP 並列、預設 ADB、可手動切
- [ ] MTP 暫停/取消行為（決定第 6 節最終語意）
- [ ] 大檔（>4 GB）與多小檔批次速度，補自測數字回本文件

第二批（依實測回報）：暫停語意定案、快取失效處理強化、
裝置怪癖、Compose 版經 JNI 跟上。
