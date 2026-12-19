# OmniAdb WFX plugin for Total Commander

Android devices appear as folders in TC's Network Neighborhood
(`\\ADB Devices\<serial>\sdcard\...`). TC's own dual panes, F5/F6
dialogs and F2 Queue drive transfers; the plugin delegates to
commander-core (radb blocking API with per-chunk progress wired to
TC's ProgressProc, abort included).

Root listing shows `[Refresh devices]` and `[Restart ADB server]`
virtual actions plus one folder per plugged-in device. Devices only
appear while plugged in; press Ctrl+R to re-read after plugging.
The ADB server is started when the plugin loads; an `adb` binary on
PATH (or ADBUTILS_ADB_PATH) is needed only if the server is not
already running.

## Build & install

CI builds the Windows x64 plugin: download the `OmniAdb-wfx64`
artifact from GitHub Actions, unzip it in Total Commander and accept
the auto-install prompt (pluginst.inf), or copy `OmniAdb.wfx64`
manually and register it under Configuration > Plugins > File system.

Local build: `cargo build -p tc-wfx --release`, rename
`target/release/omni_adb_wfx.dll` to `OmniAdb.wfx64`.
