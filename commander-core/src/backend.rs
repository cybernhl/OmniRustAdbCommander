//! Blocking filesystem backends. The core boundary is synchronous on
//! purpose: no async runtime leaks into UI shells. The queue worker thread
//! is the only place transfers block.

use crate::model::{CoreError, CoreResult, DeviceInfo, Endpoint, FileEntry};
use std::fs::File;
use std::io::{Read, Write};
use std::path::Path;

/// Progress sink: (transferred bytes, total if known). Return false to cancel.
pub type ProgressSink<'a> = &'a mut (dyn FnMut(u64, Option<u64>) -> bool + Send);

pub trait Backend: Send + Sync {
    fn list(&self, path: &str) -> CoreResult<Vec<FileEntry>>;
    fn stat(&self, path: &str) -> CoreResult<FileEntry>;
    fn mkdir(&self, path: &str) -> CoreResult<()>;
    fn delete(&self, path: &str) -> CoreResult<()>;
    fn rename(&self, old: &str, new: &str) -> CoreResult<()>;
    /// Copy `path` on this backend to a local file, reporting progress.
    fn download(&self, path: &str, local: &Path, progress: ProgressSink) -> CoreResult<()>;
    /// Copy a local file to `path` on this backend, reporting progress.
    fn upload(&self, local: &Path, path: &str, progress: ProgressSink) -> CoreResult<()>;
}

pub fn backend_for(endpoint: &Endpoint) -> Box<dyn Backend> {
    match endpoint {
        Endpoint::Local => Box::new(LocalBackend),
        Endpoint::Adb { serial } => Box::new(AdbBackend {
            serial: serial.clone(),
        }),
        Endpoint::Mtp { device_id } => Box::new(crate::mtp::MtpBackend {
            device_id: device_id.clone(),
        }),
    }
}

const CHUNK: usize = 64 * 1024;

fn copy_chunked(src: &Path, dst: &Path, progress: ProgressSink) -> CoreResult<()> {
    let total = std::fs::metadata(src).map(|m| m.len()).ok();
    if let Some(parent) = dst.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)?;
        }
    }
    let mut reader = File::open(src)?;
    let mut writer = File::create(dst)?;
    let mut buf = vec![0u8; CHUNK];
    let mut done: u64 = 0;
    if !progress(0, total) {
        return Err(CoreError("cancelled".into()));
    }
    loop {
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        writer.write_all(&buf[..n])?;
        done += n as u64;
        if !progress(done, total) {
            return Err(CoreError("cancelled".into()));
        }
    }
    Ok(())
}

pub struct LocalBackend;

impl Backend for LocalBackend {
    fn list(&self, path: &str) -> CoreResult<Vec<FileEntry>> {
        let mut out = Vec::new();
        for entry in std::fs::read_dir(path)? {
            let entry = entry?;
            let meta = entry.metadata()?;
            let name = entry.file_name().to_string_lossy().into_owned();
            out.push(FileEntry {
                is_hidden: name.starts_with('.'),
                name,
                size: if meta.is_dir() { 0 } else { meta.len() },
                modified: meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                    .map(|d| d.as_secs()),
                is_dir: meta.is_dir(),
            });
        }
        out.sort_by(|a, b| b.is_dir.cmp(&a.is_dir).then(a.name.cmp(&b.name)));
        Ok(out)
    }

    fn stat(&self, path: &str) -> CoreResult<FileEntry> {
        let meta = std::fs::metadata(path)?;
        let name = Path::new(path)
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| path.to_string());
        Ok(FileEntry {
            is_hidden: name.starts_with('.'),
            name,
            size: if meta.is_dir() { 0 } else { meta.len() },
            modified: meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_secs()),
            is_dir: meta.is_dir(),
        })
    }

    fn mkdir(&self, path: &str) -> CoreResult<()> {
        std::fs::create_dir_all(path)?;
        Ok(())
    }

    fn delete(&self, path: &str) -> CoreResult<()> {
        let meta = std::fs::metadata(path)?;
        if meta.is_dir() {
            std::fs::remove_dir_all(path)?;
        } else {
            std::fs::remove_file(path)?;
        }
        Ok(())
    }

    fn rename(&self, old: &str, new: &str) -> CoreResult<()> {
        std::fs::rename(old, new)?;
        Ok(())
    }

    fn download(&self, path: &str, local: &Path, progress: ProgressSink) -> CoreResult<()> {
        copy_chunked(Path::new(path), local, progress)
    }

    fn upload(&self, local: &Path, path: &str, progress: ProgressSink) -> CoreResult<()> {
        copy_chunked(local, Path::new(path), progress)
    }
}

/// Android device backend over radb's blocking client. Each operation opens
/// a fresh connection to the ADB server (127.0.0.1:5037); the server itself
/// is started by [`ensure_adb_server`] / [`restart_adb_server`].
pub struct AdbBackend {
    pub serial: String,
}

impl AdbBackend {
    fn device(&self) -> radb::blocking::AdbDevice {
        // Opt-in sync transfer timeout: a stuck push/pull fails after
        // 30s instead of locking the local file forever. Scoped to
        // transfers only; shell/logcat streams stay timeout-free.
        radb::blocking::AdbClient::default()
            .device(self.serial.clone())
            .with_transfer_io_timeout(Some(std::time::Duration::from_secs(30)))
    }
}

fn shell_quote(path: &str) -> String {
    format!("'{}'", path.replace('\'', "'\\''"))
}

impl Backend for AdbBackend {
    fn list(&self, path: &str) -> CoreResult<Vec<FileEntry>> {
        let infos = self
            .device()
            .list(path)
            .map_err(|e| CoreError(e.to_string()))?;
        let mut out: Vec<FileEntry> = infos
            .into_iter()
            .filter(|i| i.path != "." && i.path != "..")
            .map(|i| FileEntry {
                is_hidden: i.path.starts_with('.'),
                is_dir: i.mode & 0o170000 == 0o040000,
                name: i.path,
                size: i.size as u64,
                modified: Some(i.mtime as u64),
            })
            .collect();
        out.sort_by(|a, b| b.is_dir.cmp(&a.is_dir).then(a.name.cmp(&b.name)));
        Ok(out)
    }

    fn stat(&self, path: &str) -> CoreResult<FileEntry> {
        let info = self
            .device()
            .stat(path)
            .map_err(|e| CoreError(e.to_string()))?;
        if info.mode == 0 {
            return Err(CoreError(format!("not found: {path}")));
        }
        let name = path
            .trim_end_matches('/')
            .rsplit('/')
            .next()
            .unwrap_or(path)
            .to_string();
        Ok(FileEntry {
            is_hidden: name.starts_with('.'),
            is_dir: info.mode & 0o170000 == 0o040000,
            name,
            size: info.size as u64,
            modified: Some(info.mtime as u64),
        })
    }

    fn mkdir(&self, path: &str) -> CoreResult<()> {
        self.device()
            .shell(format!("mkdir -p {}", shell_quote(path)))
            .map_err(|e| CoreError(e.to_string()))?;
        Ok(())
    }

    fn delete(&self, path: &str) -> CoreResult<()> {
        self.device()
            .shell(format!("rm -rf {}", shell_quote(path)))
            .map_err(|e| CoreError(e.to_string()))?;
        Ok(())
    }

    fn rename(&self, old: &str, new: &str) -> CoreResult<()> {
        self.device()
            .shell(format!("mv {} {}", shell_quote(old), shell_quote(new)))
            .map_err(|e| CoreError(e.to_string()))?;
        Ok(())
    }

    fn download(&self, path: &str, local: &Path, progress: ProgressSink) -> CoreResult<()> {
        if let Some(parent) = local.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent)?;
            }
        }
        let mut sink = |p: radb::TransferProgress| progress(p.transferred, p.total);
        self.device()
            .pull_with_progress(path, local, &mut sink)
            .map_err(|e| CoreError(e.to_string()))?;
        Ok(())
    }

    fn upload(&self, local: &Path, path: &str, progress: ProgressSink) -> CoreResult<()> {
        let mut sink = |p: radb::TransferProgress| progress(p.transferred, p.total);
        self.device()
            .push_with_progress(local, path, &mut sink)
            .map_err(|e| CoreError(e.to_string()))?;
        Ok(())
    }
}

/// Start the ADB server if it is not running. Needs an `adb` binary on PATH
/// (or ADBUTILS_ADB_PATH) only when the server is down; radb itself speaks
/// the client protocol and never shells out for transfers.
pub fn ensure_adb_server() -> CoreResult<()> {
    radb::util::ensure_adb_server().map_err(|e| CoreError(e.to_string()))
}

pub fn restart_adb_server() -> CoreResult<()> {
    let _ = radb::blocking::AdbClient::default().server_kill();
    ensure_adb_server()
}

pub fn list_devices() -> CoreResult<Vec<DeviceInfo>> {
    ensure_adb_server()?;
    let devices = radb::blocking::AdbClient::default()
        .list_devices()
        .map_err(|e| CoreError(e.to_string()))?;
    Ok(devices
        .into_iter()
        .filter_map(|d| {
            d.serial.map(|serial| DeviceInfo {
                serial,
                state: d
                    .state
                    .map(|s| format!("{s:?}").to_lowercase())
                    .unwrap_or_else(|| "unknown".into()),
                transport: "adb".into(),
                name: String::new(),
            })
        })
        .collect())
}

/// Local filesystem roots a UI should offer as drive slots: existing
/// Windows drive letters (`C:\`, `D:\`, ...), or home + `/` elsewhere.
pub fn local_roots() -> Vec<String> {
    #[cfg(windows)]
    {
        (b'A'..=b'Z')
            .map(|letter| format!("{}:\\", letter as char))
            .filter(|root| std::path::Path::new(root).exists())
            .collect()
    }
    #[cfg(not(windows))]
    {
        let mut roots = Vec::new();
        if let Ok(home) = std::env::var("HOME") {
            if !home.is_empty() {
                roots.push(home);
            }
        }
        roots.push("/".to_string());
        roots
    }
}

/// ADB + MTP devices merged for device lists. ADB first (preferred
/// transport: faster, mtime-preserving); the same phone may appear
/// twice, once per transport, labelled via [`DeviceInfo::label`].
/// Either side failing (no adb binary, no WPD) degrades to the other.
pub fn list_all_devices() -> Vec<DeviceInfo> {
    let mut devices = list_devices().unwrap_or_default();
    devices.extend(crate::mtp::list_mtp_devices().unwrap_or_default());
    devices
}
