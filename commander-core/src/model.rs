//! Domain model shared by every UI shell (Compose / egui / WFX / CLI).
//! Nothing in here knows about windows, themes, focus or scroll positions.

use serde::{Deserialize, Serialize};
use std::fmt;

/// Where a path lives: the local filesystem or one Android device.
#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum Endpoint {
    Local,
    Adb {
        serial: String,
    },
    /// MTP device via WPD (Windows only). `device_id` is the PnP device
    /// id WPD enumerates; paths are `/`-joined object names under the
    /// device root (storage names first), resolved to object IDs by
    /// the backend. See docs/MTP-SPEC.md.
    Mtp {
        device_id: String,
    },
}

impl fmt::Display for Endpoint {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Endpoint::Local => write!(f, "local"),
            Endpoint::Adb { serial } => write!(f, "adb:{serial}"),
            Endpoint::Mtp { device_id } => write!(f, "mtp:{device_id}"),
        }
    }
}

/// A fully qualified location a pane can point at.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Location {
    pub endpoint: Endpoint,
    pub path: String,
}

impl Location {
    pub fn local(path: impl Into<String>) -> Self {
        Self {
            endpoint: Endpoint::Local,
            path: path.into(),
        }
    }

    pub fn mtp(device_id: impl Into<String>, path: impl Into<String>) -> Self {
        Self {
            endpoint: Endpoint::Mtp {
                device_id: device_id.into(),
            },
            path: path.into(),
        }
    }

    pub fn adb(serial: impl Into<String>, path: impl Into<String>) -> Self {
        Self {
            endpoint: Endpoint::Adb {
                serial: serial.into(),
            },
            path: path.into(),
        }
    }

    /// Join a child name using the endpoint's separator convention.
    pub fn join(&self, name: &str) -> Location {
        let sep = match self.endpoint {
            Endpoint::Local if cfg!(windows) => '\\',
            _ => '/',
        };
        let base = self.path.trim_end_matches(['/', '\\']);
        Location {
            endpoint: self.endpoint.clone(),
            path: format!("{base}{sep}{name}"),
        }
    }
}

impl fmt::Display for Location {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}:{}", self.endpoint, self.path)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FileEntry {
    pub name: String,
    pub size: u64,
    /// Unix timestamp seconds, if known.
    pub modified: Option<u64>,
    pub is_dir: bool,
    pub is_hidden: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceInfo {
    pub serial: String,
    /// ADB state string: "device", "unauthorized", "offline", ...
    /// MTP devices report "device" while plugged in.
    pub state: String,
    /// Transport: "adb" or "mtp". Default keeps old JSON payloads valid.
    #[serde(default = "default_transport")]
    pub transport: String,
    /// Human-readable device name when the transport provides one
    /// (WPD friendly name); empty for ADB (serial is the label).
    #[serde(default)]
    pub name: String,
}

fn default_transport() -> String {
    "adb".to_string()
}

impl DeviceInfo {
    /// Label UIs show in device lists, with the transport marked so the
    /// same phone appearing over both ADB and MTP stays distinguishable.
    pub fn label(&self) -> String {
        let base = if self.name.is_empty() {
            self.serial.clone()
        } else {
            self.name.clone()
        };
        match self.transport.as_str() {
            "mtp" => format!("{base} (MTP)"),
            _ if self.state == "device" => format!("{base} (ADB)"),
            _ => format!("{base} (ADB, {})", self.state),
        }
    }

    /// Root location a pane opens for this device. ADB keeps the
    /// historical /sdcard default; MTP opens the device root where
    /// storage volumes are listed.
    pub fn root_location(&self) -> Location {
        match self.transport.as_str() {
            "mtp" => Location::mtp(self.serial.clone(), "/"),
            _ => Location::adb(self.serial.clone(), "/sdcard"),
        }
    }
}

pub type TaskId = u64;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum TaskKind {
    Copy {
        src: Location,
        dst: Location,
    },
    /// Copy then delete the source file (directory moves expand to
    /// Move files + Mkdir + Delete source dirs, in queue order).
    Move {
        src: Location,
        dst: Location,
    },
    Mkdir {
        dst: Location,
    },
    Delete {
        target: Location,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum TaskStatus {
    Queued,
    Running,
    Finished,
    Failed(String),
    Cancelled,
}

/// Point-in-time view of one queued task. UIs render from snapshots and
/// apply [`Event`]s between snapshots; they never own queue state.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TaskSnapshot {
    pub id: TaskId,
    pub kind: TaskKind,
    pub status: TaskStatus,
    pub transferred: u64,
    pub total: Option<u64>,
}

impl TaskSnapshot {
    pub fn percent(&self) -> Option<f64> {
        match self.total {
            Some(0) => Some(100.0),
            Some(total) => Some((self.transferred as f64 / total as f64 * 100.0).min(100.0)),
            None => None,
        }
    }
}

/// Everything a UI can ask the core to do.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum Command {
    /// Expand directories recursively and append copy tasks to the queue.
    EnqueueCopy {
        src: Location,
        dst_dir: Location,
        /// Destination name override (overwrite dialog "rename");
        /// `None` keeps the source name.
        #[serde(default)]
        dst_name: Option<String>,
    },
    EnqueueMove {
        src: Location,
        dst_dir: Location,
        #[serde(default)]
        dst_name: Option<String>,
    },
    /// Create a directory immediately (F7), not queued.
    Mkdir {
        location: Location,
    },
    /// Queue a delete task (F8).
    Delete {
        location: Location,
    },
    CancelTask {
        id: TaskId,
    },
    /// Move a still-queued task one step up/down in the pending order
    /// (Background Transfer Manager +/- buttons). Running/finished
    /// tasks do not move.
    MoveTask {
        id: TaskId,
        up: bool,
    },
    /// Cap transfer throughput; `None` (or 0) means unlimited.
    SetSpeedLimit {
        kbps: Option<u64>,
    },
    PauseQueue,
    ResumeQueue,
    /// Kill the ADB server and start it again, then rescan devices.
    RestartAdbServer,
    RefreshDevices,
}

/// Everything the core tells UIs. Delivered on a channel; the Compose shell
/// bridges it to StateFlow, a Rust UI polls it per frame, the CLI prints it.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum Event {
    DevicesChanged(Vec<DeviceInfo>),
    TaskQueued(TaskSnapshot),
    TaskStarted {
        id: TaskId,
    },
    TaskProgress {
        id: TaskId,
        transferred: u64,
        total: Option<u64>,
    },
    TaskFinished {
        id: TaskId,
    },
    TaskFailed {
        id: TaskId,
        message: String,
    },
    TaskCancelled {
        id: TaskId,
    },
    QueuePaused,
    QueueResumed,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CoreError(pub String);

impl fmt::Display for CoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.0)
    }
}

impl std::error::Error for CoreError {}

impl From<std::io::Error> for CoreError {
    fn from(e: std::io::Error) -> Self {
        CoreError(e.to_string())
    }
}

pub type CoreResult<T> = Result<T, CoreError>;

#[cfg(test)]
mod tests {
    use super::*;

    fn device(serial: &str, state: &str, transport: &str, name: &str) -> DeviceInfo {
        DeviceInfo {
            serial: serial.into(),
            state: state.into(),
            transport: transport.into(),
            name: name.into(),
        }
    }

    #[test]
    fn device_labels_mark_transport() {
        assert_eq!(
            device("ZY32KJJFG8", "device", "adb", "").label(),
            "ZY32KJJFG8 (ADB)"
        );
        assert_eq!(
            device("ZY32KJJFG8", "unauthorized", "adb", "").label(),
            "ZY32KJJFG8 (ADB, unauthorized)"
        );
        assert_eq!(
            device("\\\\?\\usb#vid_18d1", "device", "mtp", "Pixel 8").label(),
            "Pixel 8 (MTP)"
        );
    }

    #[test]
    fn root_locations_per_transport() {
        assert_eq!(
            device("ZY32KJJFG8", "device", "adb", "").root_location(),
            Location::adb("ZY32KJJFG8", "/sdcard")
        );
        assert_eq!(
            device("pnp-id", "device", "mtp", "Pixel 8").root_location(),
            Location::mtp("pnp-id", "/")
        );
    }

    #[test]
    fn device_info_json_backward_compatible() {
        // Payloads from before transport/name existed still parse,
        // defaulting to ADB.
        let parsed: DeviceInfo =
            serde_json::from_str(r#"{"serial":"ZY32KJJFG8","state":"device"}"#).unwrap();
        assert_eq!(parsed.transport, "adb");
        assert_eq!(parsed.name, "");
    }
}
