//! The single entry point every UI shell talks to.
//!
//! ```text
//! UI --Command--> Session --Event--> UI
//!                    |
//!                    +-- backend (local fs / radb) + sequential queue
//! ```

use crate::backend::{backend_for, ensure_adb_server, list_all_devices, restart_adb_server};
use crate::model::{
    Command, CoreResult, DeviceInfo, Event, FileEntry, Location, TaskId, TaskKind, TaskSnapshot,
};
use crate::queue::TransferQueue;
use std::sync::mpsc;

pub struct Session {
    queue: TransferQueue,
    events: mpsc::Sender<Event>,
}

impl Session {
    /// Create a session and the event channel UIs subscribe to.
    /// Starts the ADB server if needed (best effort: local-only use still
    /// works when no adb binary exists, device list just stays empty).
    pub fn new() -> (Self, mpsc::Receiver<Event>) {
        let (tx, rx) = mpsc::channel();
        let _ = ensure_adb_server();
        // Hotplug watcher: poll the ADB server and emit DevicesChanged
        // when the set changes, so plugging a device in after startup
        // makes its slot appear without a manual refresh. Polling (not
        // track-devices) keeps this on the blocking API every shell uses.
        {
            let tx = tx.clone();
            std::thread::spawn(move || {
                let mut last: Option<Vec<DeviceInfo>> = None;
                loop {
                    std::thread::sleep(std::time::Duration::from_secs(2));
                    let devices = list_all_devices();
                    {
                        if last.as_ref() != Some(&devices) {
                            last = Some(devices.clone());
                            if tx.send(Event::DevicesChanged(devices)).is_err() {
                                break;
                            }
                        }
                    }
                }
            });
        }
        let session = Self {
            queue: TransferQueue::new(tx.clone()),
            events: tx,
        };
        (session, rx)
    }

    pub fn execute(&self, command: Command) -> CoreResult<Vec<TaskId>> {
        match command {
            Command::EnqueueCopy {
                src,
                dst_dir,
                dst_name,
            } => self.enqueue_transfer(&src, &dst_dir, dst_name.as_deref(), false),
            Command::EnqueueMove {
                src,
                dst_dir,
                dst_name,
            } => self.enqueue_transfer(&src, &dst_dir, dst_name.as_deref(), true),
            Command::Mkdir { location } => {
                self.mkdir(&location)?;
                Ok(vec![])
            }
            Command::Delete { location } => Ok(vec![self
                .queue
                .enqueue(TaskKind::Delete { target: location })]),
            Command::CancelTask { id } => {
                self.queue.cancel(id);
                Ok(vec![])
            }
            Command::MoveTask { id, up } => {
                self.queue.move_task(id, up);
                Ok(vec![])
            }
            Command::SetSpeedLimit { kbps } => {
                self.queue.set_speed_limit(kbps);
                Ok(vec![])
            }
            Command::PauseQueue => {
                self.queue.pause();
                Ok(vec![])
            }
            Command::ResumeQueue => {
                self.queue.resume();
                Ok(vec![])
            }
            Command::RestartAdbServer => {
                restart_adb_server()?;
                self.refresh_devices()?;
                Ok(vec![])
            }
            Command::RefreshDevices => {
                self.refresh_devices()?;
                Ok(vec![])
            }
        }
    }

    /// Devices currently visible to the ADB server. A device slot exists
    /// only while the device is plugged in; UIs re-render on
    /// [`Event::DevicesChanged`].
    pub fn devices(&self) -> CoreResult<Vec<DeviceInfo>> {
        Ok(list_all_devices())
    }

    pub fn refresh_devices(&self) -> CoreResult<Vec<DeviceInfo>> {
        let devices = self.devices()?;
        let _ = self.events.send(Event::DevicesChanged(devices.clone()));
        Ok(devices)
    }

    pub fn list_dir(&self, location: &Location) -> CoreResult<Vec<FileEntry>> {
        backend_for(&location.endpoint).list(&location.path)
    }

    pub fn mkdir(&self, location: &Location) -> CoreResult<()> {
        backend_for(&location.endpoint).mkdir(&location.path)
    }

    pub fn delete(&self, location: &Location) -> CoreResult<()> {
        backend_for(&location.endpoint).delete(&location.path)
    }

    pub fn rename(&self, from: &Location, to: &Location) -> CoreResult<()> {
        backend_for(&from.endpoint).rename(&from.path, &to.path)
    }

    pub fn tasks(&self) -> Vec<TaskSnapshot> {
        self.queue.snapshot()
    }

    /// Expand `src` (file or directory, recursively) into queue tasks that
    /// copy (or move) into `dst_dir`. Returns the created task ids in order.
    /// Directory moves append Delete tasks for source dirs after their
    /// children, so the sequential queue empties dirs before removing them.
    fn enqueue_transfer(
        &self,
        src: &Location,
        dst_dir: &Location,
        dst_name: Option<&str>,
        moving: bool,
    ) -> CoreResult<Vec<TaskId>> {
        let backend = backend_for(&src.endpoint);
        let entry = backend.stat(&src.path)?;
        let mut ids = Vec::new();
        if !entry.is_dir {
            let dst = dst_dir.join(dst_name.unwrap_or(&entry.name));
            ids.push(self.queue.enqueue(if moving {
                TaskKind::Move {
                    src: src.clone(),
                    dst,
                }
            } else {
                TaskKind::Copy {
                    src: src.clone(),
                    dst,
                }
            }));
            return Ok(ids);
        }
        // Directory: mkdir task first, then children depth-first so the
        // sequential queue creates parents before copying into them.
        let dst_root = dst_dir.join(dst_name.unwrap_or(&entry.name));
        ids.push(self.queue.enqueue(TaskKind::Mkdir {
            dst: dst_root.clone(),
        }));
        self.enqueue_children(src, &dst_root, moving, &mut ids)?;
        if moving {
            ids.push(self.queue.enqueue(TaskKind::Delete {
                target: src.clone(),
            }));
        }
        Ok(ids)
    }

    fn enqueue_children(
        &self,
        src_dir: &Location,
        dst_dir: &Location,
        moving: bool,
        ids: &mut Vec<TaskId>,
    ) -> CoreResult<()> {
        for child in self.list_dir(src_dir)? {
            let src = src_dir.join(&child.name);
            let dst = dst_dir.join(&child.name);
            if child.is_dir {
                ids.push(self.queue.enqueue(TaskKind::Mkdir { dst: dst.clone() }));
                self.enqueue_children(&src, &dst, moving, ids)?;
                if moving {
                    ids.push(self.queue.enqueue(TaskKind::Delete { target: src }));
                }
            } else if moving {
                ids.push(self.queue.enqueue(TaskKind::Move { src, dst }));
            } else {
                ids.push(self.queue.enqueue(TaskKind::Copy { src, dst }));
            }
        }
        Ok(())
    }
}
