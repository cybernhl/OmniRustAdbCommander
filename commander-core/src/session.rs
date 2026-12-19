//! The single entry point every UI shell talks to.
//!
//! ```text
//! UI --Command--> Session --Event--> UI
//!                    |
//!                    +-- backend (local fs / radb) + sequential queue
//! ```

use crate::backend::{backend_for, ensure_adb_server, list_devices, restart_adb_server};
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
        let session = Self {
            queue: TransferQueue::new(tx.clone()),
            events: tx,
        };
        (session, rx)
    }

    pub fn execute(&self, command: Command) -> CoreResult<Vec<TaskId>> {
        match command {
            Command::EnqueueCopy { src, dst_dir } => self.enqueue_copy(&src, &dst_dir),
            Command::CancelTask { id } => {
                self.queue.cancel(id);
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
        list_devices()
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
    /// copy into `dst_dir`. Returns the created task ids in order.
    fn enqueue_copy(&self, src: &Location, dst_dir: &Location) -> CoreResult<Vec<TaskId>> {
        let backend = backend_for(&src.endpoint);
        let entry = backend.stat(&src.path)?;
        let mut ids = Vec::new();
        if !entry.is_dir {
            ids.push(self.queue.enqueue(TaskKind::Copy {
                src: src.clone(),
                dst: dst_dir.join(&entry.name),
            }));
            return Ok(ids);
        }
        // Directory: mkdir task first, then children depth-first so the
        // sequential queue creates parents before copying into them.
        let dst_root = dst_dir.join(&entry.name);
        ids.push(self.queue.enqueue(TaskKind::Mkdir {
            dst: dst_root.clone(),
        }));
        self.enqueue_children(src, &dst_root, &mut ids)?;
        Ok(ids)
    }

    fn enqueue_children(
        &self,
        src_dir: &Location,
        dst_dir: &Location,
        ids: &mut Vec<TaskId>,
    ) -> CoreResult<()> {
        for child in self.list_dir(src_dir)? {
            let src = src_dir.join(&child.name);
            let dst = dst_dir.join(&child.name);
            if child.is_dir {
                ids.push(self.queue.enqueue(TaskKind::Mkdir { dst: dst.clone() }));
                self.enqueue_children(&src, &dst, ids)?;
            } else {
                ids.push(self.queue.enqueue(TaskKind::Copy { src, dst }));
            }
        }
        Ok(())
    }
}
