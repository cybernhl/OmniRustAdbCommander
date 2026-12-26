//! Total Commander WFX filesystem plugin: Android devices appear as
//! folders in TC's Network Neighborhood, so TC's own dual panes, F5/F6
//! dialogs and F2 Queue drive the transfers. All real work is delegated
//! to commander-core backends. Both transports are listed at the root:
//! ADB (preferred: faster, mtime-preserving) and MTP/WPD (no developer
//! mode needed; direct WPD calls bypass Explorer's Shell layer and its
//! whole-batch space pre-check + Temp staging, see docs/MTP-SPEC.md).
//!
//! Path mapping inside the plugin:
//!   `\`                                device list + virtual actions
//!   `\<serial> (ADB)\sdcard\Download`  -> ADB device path `/sdcard/Download`
//!   `\<name> (MTP)\Internal storage`   -> MTP storage root
//!
//! Root labels are resolved through a registry filled by the root
//! listing (WPD PnP ids contain backslashes and cannot ride in a TC
//! path). A bare serial still parses as ADB for old bookmarks.
//!
//! Build (Windows x64): `cargo build -p tc-wfx --release`, rename
//! `omni_adb_wfx.dll` to `OmniAdb.wfx64`, install via pluginst.inf zip.

// Exported Fs* functions are called by Total Commander with valid
// pointers per the WFX SDK contract; they cannot be `unsafe fn` in the
// exported ABI sense TC expects, so the lint is allowed crate-wide.
#![allow(clippy::not_unsafe_ptr_arg_deref)]

use commander_core::backend::{
    backend_for, ensure_adb_server, list_all_devices, restart_adb_server,
};
use commander_core::model::{Endpoint, FileEntry};
use std::collections::HashMap;
use std::ffi::c_void;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::Mutex;

// ---- WFX constants (fsplugin.pas, SDK 2.1) ----
const FS_FILE_OK: i32 = 0;
const FS_FILE_EXISTS: i32 = 1;
const FS_FILE_NOTFOUND: i32 = 2;
const FS_FILE_READERROR: i32 = 3;
const FS_FILE_WRITEERROR: i32 = 4;
const FS_FILE_USERABORT: i32 = 5;
const FS_FILE_NOTSUPPORTED: i32 = 6;
const FS_EXEC_OK: i32 = 0;
const FS_EXEC_ERROR: i32 = 1;
const FS_COPYFLAGS_OVERWRITE: i32 = 1;
const FS_COPYFLAGS_MOVE: i32 = 4;
// FsGetBackgroundFlags (fsplugin.pas): transfers may run in TC's
// background queue (F2). Each operation opens a fresh ADB connection,
// so BG_ASK_USER (separate connection) is not needed.
const BG_DOWNLOAD: i32 = 1;
const BG_UPLOAD: i32 = 2;
// Win32 last-error codes TC checks after FsFindFirst returns
// INVALID_HANDLE_VALUE (guide): ERROR_NO_MORE_FILES = directory exists
// but is empty; anything else = directory does not exist.
const ERROR_FILE_NOT_FOUND: u32 = 2;
const ERROR_NO_MORE_FILES: u32 = 18;

const FILE_ATTRIBUTE_DIRECTORY: u32 = 0x10;
const FILE_ATTRIBUTE_NORMAL: u32 = 0x80;
const FILE_ATTRIBUTE_HIDDEN: u32 = 0x02;
const INVALID_HANDLE: *mut c_void = -1isize as *mut c_void;

const ACTION_RESTART: &str = "[Restart ADB server]";
const ACTION_REFRESH: &str = "[Refresh devices]";
const NO_DEVICE: &str =
    "[No device detected - plug in USB (ADB authorize or MTP file transfer), then Refresh]";
const ADB_ERROR_PREFIX: &str = "[ADB error: ";

type ProgressProcW = Option<unsafe extern "system" fn(i32, *const u16, *const u16, i32) -> i32>;
type LogProcW = Option<unsafe extern "system" fn(i32, i32, *const u16)>;
type RequestProcW =
    Option<unsafe extern "system" fn(i32, i32, *const u16, *const u16, *mut u16, i32) -> i32>;

static PLUGIN_NR: AtomicI32 = AtomicI32::new(0);
static PROGRESS_PROC: Mutex<ProgressProcW> = Mutex::new(None);

#[repr(C)]
#[derive(Clone, Copy)]
pub struct FileTime {
    low: u32,
    high: u32,
}

#[repr(C)]
pub struct Win32FindDataW {
    file_attributes: u32,
    creation_time: FileTime,
    last_access_time: FileTime,
    last_write_time: FileTime,
    file_size_high: u32,
    file_size_low: u32,
    reserved0: u32,
    reserved1: u32,
    file_name: [u16; 260],
    alternate_file_name: [u16; 14],
}

pub struct RemoteInfo {
    _private: [u8; 0],
}

// ---- path mapping ----

#[derive(Debug, PartialEq)]
enum PluginPath {
    Root,
    Device { endpoint: Endpoint, path: String },
    Action(&'static str),
}

/// Root label -> endpoint, filled by every root listing. TC paths carry
/// the label (`Pixel 8 (MTP)`), never the raw WPD PnP id.
static DEVICE_REGISTRY: Mutex<Option<HashMap<String, Endpoint>>> = Mutex::new(None);

fn register_device(label: &str, endpoint: Endpoint) {
    DEVICE_REGISTRY
        .lock()
        .unwrap()
        .get_or_insert_with(HashMap::new)
        .insert(label.to_string(), endpoint);
}

fn lookup_device(label: &str) -> Option<Endpoint> {
    DEVICE_REGISTRY
        .lock()
        .unwrap()
        .as_ref()
        .and_then(|map| map.get(label).cloned())
}

fn parse_path(path: &str) -> PluginPath {
    let trimmed = path.trim_matches('\\');
    if trimmed.is_empty() {
        return PluginPath::Root;
    }
    if trimmed == ACTION_RESTART {
        return PluginPath::Action(ACTION_RESTART);
    }
    if trimmed == ACTION_REFRESH || trimmed == NO_DEVICE || trimmed.starts_with(ADB_ERROR_PREFIX) {
        return PluginPath::Action(ACTION_REFRESH);
    }
    let mut parts = trimmed.splitn(2, '\\');
    let label = parts.next().unwrap_or_default().to_string();
    let rest = parts.next().unwrap_or_default().replace('\\', "/");
    // Registry hit (label from the root listing) wins; otherwise treat
    // the first component as a bare ADB serial (pre-MTP bookmarks and
    // the old "serial (state)" labels).
    let endpoint = lookup_device(&label).unwrap_or_else(|| Endpoint::Adb {
        serial: label.split(" (").next().unwrap_or(&label).to_string(),
    });
    PluginPath::Device {
        endpoint,
        path: if rest.is_empty() {
            "/".to_string()
        } else {
            format!("/{rest}")
        },
    }
}

fn entry(name: &str, is_dir: bool, size: u64, modified: Option<u64>) -> FileEntry {
    FileEntry {
        name: name.to_string(),
        size,
        modified,
        is_dir,
        is_hidden: name.starts_with('.'),
    }
}

fn list_plugin_dir(path: &str) -> Result<Vec<FileEntry>, i32> {
    match parse_path(path) {
        PluginPath::Root => {
            // Root listing is the device detection point: devices appear
            // only while plugged in; Ctrl+R re-reads this.
            let mut out = vec![
                entry(ACTION_REFRESH, false, 0, None),
                entry(ACTION_RESTART, false, 0, None),
            ];
            // list_all_devices() merges ADB (ensure_adb_server first,
            // so a not-yet-started server is not a reason for an empty
            // root) with WPD/MTP enumeration; either side failing
            // degrades to the other. An empty root still shows a
            // visible diagnostic entry so "plugin loaded, no device"
            // looks different from "plugin not registered at all".
            // All ADB states (unauthorized, offline, ...) are listed.
            let devices = list_all_devices();
            if devices.is_empty() {
                out.push(entry(NO_DEVICE, false, 0, None));
            }
            // ADB first (preferred transport), MTP after; the same
            // phone may appear twice, labelled by transport. Labels
            // are made unique so the registry lookup stays exact.
            let mut used: Vec<String> = Vec::new();
            for device in devices {
                let mut label = device.label();
                if used.contains(&label) {
                    let mut n = 2;
                    while used.contains(&format!("{label} #{n}")) {
                        n += 1;
                    }
                    label = format!("{label} #{n}");
                }
                used.push(label.clone());
                let endpoint = match device.transport.as_str() {
                    "mtp" => Endpoint::Mtp {
                        device_id: device.serial.clone(),
                    },
                    _ => Endpoint::Adb {
                        serial: device.serial.clone(),
                    },
                };
                register_device(&label, endpoint);
                out.push(entry(&label, true, 0, None));
            }
            Ok(out)
        }
        PluginPath::Device { endpoint, path } => backend_for(&endpoint)
            .list(&path)
            .map_err(|_| FS_FILE_NOTFOUND),
        PluginPath::Action(_) => Err(FS_FILE_NOTFOUND),
    }
}

fn device_of(path: &str) -> Option<(Endpoint, String)> {
    match parse_path(path) {
        PluginPath::Device { endpoint, path } => Some((endpoint, path)),
        _ => None,
    }
}

// ---- wide string helpers ----

unsafe fn from_wide(ptr: *const u16) -> String {
    if ptr.is_null() {
        return String::new();
    }
    let mut len = 0;
    while *ptr.add(len) != 0 {
        len += 1;
    }
    String::from_utf16_lossy(std::slice::from_raw_parts(ptr, len))
}

fn to_wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(std::iter::once(0)).collect()
}

fn fill_find_data(data: &mut Win32FindDataW, entry: &FileEntry) {
    data.file_attributes = if entry.is_dir {
        FILE_ATTRIBUTE_DIRECTORY
    } else {
        FILE_ATTRIBUTE_NORMAL
    } | if entry.is_hidden {
        FILE_ATTRIBUTE_HIDDEN
    } else {
        0
    };
    // Unix seconds -> Windows FILETIME (100ns ticks since 1601).
    let ticks = entry
        .modified
        .map(|secs| (secs + 11_644_473_600) * 10_000_000)
        .unwrap_or(0);
    let ft = FileTime {
        low: ticks as u32,
        high: (ticks >> 32) as u32,
    };
    data.creation_time = ft;
    data.last_access_time = ft;
    data.last_write_time = ft;
    data.file_size_high = (entry.size >> 32) as u32;
    data.file_size_low = entry.size as u32;
    data.reserved0 = 0;
    data.reserved1 = 0;
    data.file_name = [0; 260];
    for (dst, src) in data
        .file_name
        .iter_mut()
        .zip(entry.name.encode_utf16().take(259))
    {
        *dst = src;
    }
    data.alternate_file_name = [0; 14];
}

fn report_progress(source: &str, target: &str, percent: i32) -> bool {
    // Returns true when TC asks to abort.
    let proc = *PROGRESS_PROC.lock().unwrap();
    match proc {
        Some(proc) => {
            let src = to_wide(source);
            let dst = to_wide(target);
            let rc = unsafe {
                proc(
                    PLUGIN_NR.load(Ordering::SeqCst),
                    src.as_ptr(),
                    dst.as_ptr(),
                    percent,
                )
            };
            rc != 0
        }
        None => false,
    }
}

// ---- mandatory exports ----

#[no_mangle]
pub extern "system" fn FsInitW(
    plugin_nr: i32,
    progress_proc: ProgressProcW,
    _log_proc: LogProcW,
    _request_proc: RequestProcW,
) -> i32 {
    PLUGIN_NR.store(plugin_nr, Ordering::SeqCst);
    *PROGRESS_PROC.lock().unwrap() = progress_proc;
    // Bring ADB up with the plugin, without blocking TC's load.
    std::thread::spawn(|| {
        let _ = ensure_adb_server();
    });
    0
}

/// ANSI stub: 64-bit TC uses the W functions; this exists so TC's plugin
/// detection is satisfied.
#[no_mangle]
pub extern "system" fn FsInit(
    _plugin_nr: i32,
    _progress: *mut c_void,
    _log: *mut c_void,
    _request: *mut c_void,
) -> i32 {
    0
}

/// ANSI mandatory stubs. The guide lists FsInit/FsFindFirst/FsFindNext/
/// FsFindClose as mandatory; 64-bit TC calls the W variants, but the ANSI
/// names must exist for TC's plugin detection. They only report errors.
#[no_mangle]
pub extern "system" fn FsFindFirst(_path: *const u8, _find_data: *mut c_void) -> *mut c_void {
    set_last_error(ERROR_FILE_NOT_FOUND);
    INVALID_HANDLE
}

#[no_mangle]
pub extern "system" fn FsFindNext(_handle: *mut c_void, _find_data: *mut c_void) -> i32 {
    0
}

#[repr(C)]
pub struct FsDefaultParamStruct {
    size: i32,
    plugin_interface_version_low: i32,
    plugin_interface_version_hi: i32,
    default_ini_name: [u8; 260],
}

/// Optional per guide; accept and ignore (no ini settings yet). Present
/// so TC versions that probe it see a well-formed plugin.
#[no_mangle]
pub extern "system" fn FsSetDefaultParams(_dps: *const FsDefaultParamStruct) {}

/// Allow TC background transfers / F2 queue for upload and download.
#[no_mangle]
pub extern "system" fn FsGetBackgroundFlags() -> i32 {
    BG_DOWNLOAD | BG_UPLOAD
}

#[no_mangle]
pub extern "system" fn FsDisconnectW(_disconnect_root: *const u16) -> i32 {
    1
}

#[no_mangle]
pub extern "system" fn FsStatusInfoW(
    _remote_dir: *const u16,
    _info_start_end: i32,
    _info_operation: i32,
) {
}

#[no_mangle]
pub extern "system" fn FsGetDefRootName(root_name: *mut u8, max_len: i32) {
    let name = b"External Android Device";
    if root_name.is_null() || max_len <= 0 {
        return;
    }
    let count = name.len().min((max_len - 1) as usize);
    unsafe {
        std::ptr::copy_nonoverlapping(name.as_ptr(), root_name, count);
        *root_name.add(count) = 0;
    }
}

#[cfg(windows)]
fn set_last_error(code: u32) {
    extern "system" {
        fn SetLastError(dw_err_code: u32);
    }
    unsafe { SetLastError(code) };
}
#[cfg(not(windows))]
fn set_last_error(_code: u32) {}

struct FindState {
    entries: std::vec::IntoIter<FileEntry>,
}

#[no_mangle]
pub extern "system" fn FsFindFirstW(
    path: *const u16,
    find_data: *mut Win32FindDataW,
) -> *mut c_void {
    let path = unsafe { from_wide(path) };
    // Never panic across the FFI boundary into TC.
    let result = std::panic::catch_unwind(|| list_plugin_dir(&path));
    match result {
        Ok(Ok(entries)) if !entries.is_empty() => {
            let mut iter = entries.into_iter();
            let first = iter.next().unwrap();
            if !find_data.is_null() {
                fill_find_data(unsafe { &mut *find_data }, &first);
            }
            Box::into_raw(Box::new(FindState { entries: iter })) as *mut c_void
        }
        Ok(Ok(_empty)) => {
            // Directory exists but is empty (guide: INVALID_HANDLE_VALUE
            // + ERROR_NO_MORE_FILES, FindData zeroed).
            if !find_data.is_null() {
                unsafe { std::ptr::write_bytes(find_data, 0, 1) };
            }
            set_last_error(ERROR_NO_MORE_FILES);
            INVALID_HANDLE
        }
        _ => {
            if !find_data.is_null() {
                unsafe { std::ptr::write_bytes(find_data, 0, 1) };
            }
            set_last_error(ERROR_FILE_NOT_FOUND);
            INVALID_HANDLE
        }
    }
}

#[no_mangle]
pub extern "system" fn FsFindNextW(handle: *mut c_void, find_data: *mut Win32FindDataW) -> i32 {
    if handle.is_null() || handle == INVALID_HANDLE {
        return 0;
    }
    let state = unsafe { &mut *(handle as *mut FindState) };
    match state.entries.next() {
        Some(entry) => {
            if !find_data.is_null() {
                fill_find_data(unsafe { &mut *find_data }, &entry);
            }
            1
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn FsFindClose(handle: *mut c_void) -> i32 {
    if !handle.is_null() && handle != INVALID_HANDLE {
        unsafe { drop(Box::from_raw(handle as *mut FindState)) };
    }
    0
}

// ---- transfers ----

#[no_mangle]
pub extern "system" fn FsGetFileW(
    remote_name: *const u16,
    local_name: *const u16,
    copy_flags: i32,
    _remote_info: *const RemoteInfo,
) -> i32 {
    let remote = unsafe { from_wide(remote_name) };
    let local = unsafe { from_wide(local_name) };
    let Some((endpoint, path)) = device_of(&remote) else {
        return FS_FILE_NOTSUPPORTED;
    };
    let local_path = PathBuf::from(&local);
    if local_path.exists() && copy_flags & FS_COPYFLAGS_OVERWRITE == 0 {
        return FS_FILE_EXISTS;
    }
    let backend = backend_for(&endpoint);
    let mut aborted = false;
    let result = backend.download(&path, &local_path, &mut |done, total| {
        let percent = match total {
            Some(total) if total > 0 => (done * 100 / total) as i32,
            _ => 0,
        };
        aborted = report_progress(&remote, &local, percent.min(100));
        !aborted
    });
    match result {
        Ok(()) => {
            report_progress(&remote, &local, 100);
            if copy_flags & FS_COPYFLAGS_MOVE != 0 {
                let _ = backend.delete(&path);
            }
            FS_FILE_OK
        }
        Err(_) if aborted => FS_FILE_USERABORT,
        Err(_) => FS_FILE_READERROR,
    }
}

#[no_mangle]
pub extern "system" fn FsPutFileW(
    local_name: *const u16,
    remote_name: *const u16,
    copy_flags: i32,
) -> i32 {
    let local = unsafe { from_wide(local_name) };
    let remote = unsafe { from_wide(remote_name) };
    let Some((endpoint, path)) = device_of(&remote) else {
        return FS_FILE_NOTSUPPORTED;
    };
    let backend = backend_for(&endpoint);
    if copy_flags & FS_COPYFLAGS_OVERWRITE == 0 && backend.stat(&path).is_ok() {
        return FS_FILE_EXISTS;
    }
    let mut aborted = false;
    let result = backend.upload(Path::new(&local), &path, &mut |done, total| {
        let percent = match total {
            Some(total) if total > 0 => (done * 100 / total) as i32,
            _ => 0,
        };
        aborted = report_progress(&local, &remote, percent.min(100));
        !aborted
    });
    match result {
        Ok(()) => {
            report_progress(&local, &remote, 100);
            if copy_flags & FS_COPYFLAGS_MOVE != 0 {
                let _ = std::fs::remove_file(&local);
            }
            FS_FILE_OK
        }
        Err(_) if aborted => FS_FILE_USERABORT,
        Err(_) => FS_FILE_WRITEERROR,
    }
}

#[no_mangle]
pub extern "system" fn FsRenMovFileW(
    old_name: *const u16,
    new_name: *const u16,
    move_file: i32,
    overwrite: i32,
    _remote_info: *const RemoteInfo,
) -> i32 {
    let old = unsafe { from_wide(old_name) };
    let new = unsafe { from_wide(new_name) };
    let (Some((old_endpoint, old_path)), Some((new_endpoint, new_path))) =
        (device_of(&old), device_of(&new))
    else {
        return FS_FILE_NOTSUPPORTED;
    };
    let new_backend = backend_for(&new_endpoint);
    if overwrite == 0 && new_backend.stat(&new_path).is_ok() {
        return FS_FILE_EXISTS;
    }
    if old_endpoint == new_endpoint {
        // Same device: rename in place when moving; copy via temp otherwise.
        if move_file != 0 {
            return match new_backend.rename(&old_path, &new_path) {
                Ok(()) => FS_FILE_OK,
                Err(_) => FS_FILE_WRITEERROR,
            };
        }
    }
    // Cross-device or copy: download to temp, upload, delete if move.
    let tmp = std::env::temp_dir().join(format!("omni-wfx-{}", std::process::id()));
    let old_backend = backend_for(&old_endpoint);
    let mut aborted = false;
    let mut progress = |done: u64, total: Option<u64>| {
        let percent = match total {
            Some(total) if total > 0 => (done * 100 / total) as i32,
            _ => 0,
        };
        aborted = report_progress(&old, &new, percent.min(100));
        !aborted
    };
    let result = old_backend
        .download(&old_path, &tmp, &mut progress)
        .and_then(|()| new_backend.upload(&tmp, &new_path, &mut progress));
    let _ = std::fs::remove_file(&tmp);
    match result {
        Ok(()) => {
            if move_file != 0 {
                let _ = old_backend.delete(&old_path);
            }
            FS_FILE_OK
        }
        Err(_) if aborted => FS_FILE_USERABORT,
        Err(_) => FS_FILE_WRITEERROR,
    }
}

// ---- directory / delete / execute ----

#[no_mangle]
pub extern "system" fn FsMkDirW(path: *const u16) -> i32 {
    // A panic must never unwind across the FFI boundary into TC.
    std::panic::catch_unwind(|| fs_mkdir(path)).unwrap_or(0)
}

fn fs_mkdir(path: *const u16) -> i32 {
    let path = unsafe { from_wide(path) };
    match device_of(&path) {
        Some((endpoint, device_path)) => match backend_for(&endpoint).mkdir(&device_path) {
            Ok(()) => 1,
            Err(_) => 0,
        },
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn FsDeleteFileW(remote_name: *const u16) -> i32 {
    std::panic::catch_unwind(|| fs_delete_file(remote_name)).unwrap_or(0)
}

fn fs_delete_file(remote_name: *const u16) -> i32 {
    let remote = unsafe { from_wide(remote_name) };
    match device_of(&remote) {
        Some((endpoint, path)) => match backend_for(&endpoint).delete(&path) {
            Ok(()) => 1,
            Err(_) => 0,
        },
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn FsRemoveDirW(remote_name: *const u16) -> i32 {
    FsDeleteFileW(remote_name)
}

#[no_mangle]
pub extern "system" fn FsExecuteFileW(
    _main_win: *mut c_void,
    remote_name: *mut u16,
    verb: *const u16,
) -> i32 {
    let remote = unsafe { from_wide(remote_name) };
    let verb = unsafe { from_wide(verb) };
    if verb != "open" {
        return FS_EXEC_ERROR;
    }
    match parse_path(&remote) {
        PluginPath::Action(ACTION_RESTART) => match restart_adb_server() {
            // FS_EXEC_OK makes TC re-read the panel, so the device list
            // refreshes after the restart.
            Ok(()) => FS_EXEC_OK,
            Err(_) => FS_EXEC_ERROR,
        },
        PluginPath::Action(ACTION_REFRESH) => {
            let _ = ensure_adb_server();
            FS_EXEC_OK
        }
        _ => FS_EXEC_ERROR,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_root_and_device_paths() {
        assert_eq!(parse_path("\\"), PluginPath::Root);
        assert_eq!(parse_path(""), PluginPath::Root);
        assert_eq!(
            parse_path("\\emulator-5554\\sdcard\\Download"),
            PluginPath::Device {
                endpoint: Endpoint::Adb {
                    serial: "emulator-5554".into()
                },
                path: "/sdcard/Download".into()
            }
        );
        assert_eq!(
            parse_path("\\emulator-5554"),
            PluginPath::Device {
                endpoint: Endpoint::Adb {
                    serial: "emulator-5554".into()
                },
                path: "/".into()
            }
        );
        assert_eq!(
            parse_path("\\[Restart ADB server]"),
            PluginPath::Action(ACTION_RESTART)
        );
    }

    #[test]
    fn win32_find_data_w_layout() {
        // WIN32_FIND_DATAW is 592 bytes; TC allocates it and reads fields
        // at fixed offsets, so size/alignment must match exactly.
        assert_eq!(std::mem::size_of::<Win32FindDataW>(), 592);
        assert_eq!(std::mem::align_of::<Win32FindDataW>(), 4);
        assert_eq!(std::mem::size_of::<FsDefaultParamStruct>(), 272);
    }

    #[test]
    fn root_diagnostics_are_actions() {
        assert_eq!(
            parse_path("\\[No device detected - plug in USB (ADB authorize or MTP file transfer), then Refresh]"),
            PluginPath::Action(ACTION_REFRESH)
        );
        assert_eq!(
            parse_path("\\[ADB error: adb not found]"),
            PluginPath::Action(ACTION_REFRESH)
        );
        assert_eq!(parse_path("\\\\"), PluginPath::Root);
    }

    #[test]
    fn mtp_label_resolves_through_registry() {
        register_device(
            "Pixel 8 (MTP)",
            Endpoint::Mtp {
                device_id: "\\\\?\\usb#vid_18d1".into(),
            },
        );
        assert_eq!(
            parse_path("\\Pixel 8 (MTP)\\Internal storage\\DCIM"),
            PluginPath::Device {
                endpoint: Endpoint::Mtp {
                    device_id: "\\\\?\\usb#vid_18d1".into()
                },
                path: "/Internal storage/DCIM".into()
            }
        );
        // ADB label with transport suffix falls back to bare serial
        // when the registry has not seen it (fresh TC start).
        assert_eq!(
            parse_path("\\ZY32KJJFG8 (ADB)\\sdcard"),
            PluginPath::Device {
                endpoint: Endpoint::Adb {
                    serial: "ZY32KJJFG8".into()
                },
                path: "/sdcard".into()
            }
        );
    }

    #[test]
    fn find_data_fill() {
        let mut data = Win32FindDataW {
            file_attributes: 0,
            creation_time: FileTime { low: 0, high: 0 },
            last_access_time: FileTime { low: 0, high: 0 },
            last_write_time: FileTime { low: 0, high: 0 },
            file_size_high: 0,
            file_size_low: 0,
            reserved0: 0,
            reserved1: 0,
            file_name: [0; 260],
            alternate_file_name: [0; 14],
        };
        fill_find_data(&mut data, &entry("影片.mp4", false, 5_000_000_000, Some(0)));
        assert_eq!(data.file_size_high, 1);
        assert_eq!(data.file_attributes, FILE_ATTRIBUTE_NORMAL);
        let name: String = data
            .file_name
            .iter()
            .take_while(|c| **c != 0)
            .map(|c| char::from_u32(*c as u32).unwrap())
            .collect();
        assert_eq!(name, "影片.mp4");
    }
}
