//! commander-core: the UI-independent core shared by the Compose desktop
//! app, a future Rust UI, the Total Commander WFX plugin and the CLI.
//!
//! Boundary rules:
//! - Pure Rust, zero UI dependencies.
//! - Commands in ([`Command`]), events out ([`Event`] channel), state via
//!   snapshots ([`TaskSnapshot`]). No async runtime leaks across.
//! - Domain state (devices, queue, progress) lives here; focus, scroll,
//!   theme and animation live in each UI shell.

pub mod backend;
pub mod model;
pub mod mtp;
pub mod queue;
pub mod session;

pub use backend::local_roots;
pub use model::{
    Command, CoreError, CoreResult, DeviceInfo, Endpoint, Event, FileEntry, Location, TaskId,
    TaskKind, TaskSnapshot, TaskStatus,
};
pub use session::Session;

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    fn temp_dir(tag: &str) -> std::path::PathBuf {
        let dir =
            std::env::temp_dir().join(format!("commander-core-test-{}-{tag}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn wait_finished(rx: &mpsc::Receiver<Event>, count: usize) -> Vec<Event> {
        let mut seen = Vec::new();
        let mut finished = 0;
        while finished < count {
            let event = rx.recv_timeout(Duration::from_secs(10)).unwrap();
            if matches!(event, Event::TaskFinished { .. }) {
                finished += 1;
            }
            seen.push(event);
        }
        seen
    }

    use std::sync::mpsc;

    #[test]
    fn local_copy_reports_progress_and_finishes() {
        let src_dir = temp_dir("src");
        let dst_dir = temp_dir("dst");
        std::fs::write(src_dir.join("a.bin"), vec![7u8; 200_000]).unwrap();

        let (session, rx) = Session::new();
        let ids = session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.join("a.bin").to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        assert_eq!(ids.len(), 1);
        let events = wait_finished(&rx, 1);
        assert!(events
            .iter()
            .any(|e| matches!(e, Event::TaskProgress { transferred, .. } if *transferred > 0)));
        assert_eq!(std::fs::read(dst_dir.join("a.bin")).unwrap().len(), 200_000);
        let tasks = session.tasks();
        assert_eq!(tasks[0].status, TaskStatus::Finished);
        assert_eq!(tasks[0].percent(), Some(100.0));
    }

    #[test]
    fn directory_copy_expands_recursively_in_order() {
        let src_dir = temp_dir("tree");
        let dst_dir = temp_dir("tree-dst");
        std::fs::create_dir_all(src_dir.join("sub")).unwrap();
        std::fs::write(src_dir.join("sub/b.txt"), b"hello").unwrap();
        std::fs::write(src_dir.join("c.txt"), b"world").unwrap();

        let (session, rx) = Session::new();
        let ids = session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        // mkdir root, mkdir sub, copy b.txt, copy c.txt (order may vary by
        // listing sort, but parents precede children).
        assert_eq!(ids.len(), 4);
        wait_finished(&rx, 4);
        let root_name = src_dir.file_name().unwrap().to_string_lossy();
        assert_eq!(
            std::fs::read(dst_dir.join(&*root_name).join("sub/b.txt")).unwrap(),
            b"hello"
        );
        assert_eq!(
            std::fs::read(dst_dir.join(&*root_name).join("c.txt")).unwrap(),
            b"world"
        );
    }

    #[test]
    fn move_directory_removes_source_and_delete_queues() {
        let src_dir = temp_dir("move-tree");
        let dst_dir = temp_dir("move-dst");
        std::fs::create_dir_all(src_dir.join("sub")).unwrap();
        std::fs::write(src_dir.join("sub/b.txt"), b"hello").unwrap();

        let (session, rx) = Session::new();
        session
            .execute(Command::Mkdir {
                location: Location::local(dst_dir.join("made").to_string_lossy()),
            })
            .unwrap();
        assert!(dst_dir.join("made").is_dir());

        let ids = session
            .execute(Command::EnqueueMove {
                src: Location::local(src_dir.to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        wait_finished(&rx, ids.len());
        let root_name = src_dir.file_name().unwrap().to_string_lossy();
        assert_eq!(
            std::fs::read(dst_dir.join(&*root_name).join("sub/b.txt")).unwrap(),
            b"hello"
        );
        assert!(!src_dir.exists(), "source tree removed after move");

        let ids = session
            .execute(Command::Delete {
                location: Location::local(dst_dir.join("made").to_string_lossy()),
            })
            .unwrap();
        wait_finished(&rx, ids.len());
        assert!(!dst_dir.join("made").exists());
    }

    #[test]
    fn paused_queue_holds_tasks_until_resume() {
        let src_dir = temp_dir("pause-src");
        let dst_dir = temp_dir("pause-dst");
        std::fs::write(src_dir.join("a.txt"), b"data").unwrap();

        let (session, rx) = Session::new();
        session.execute(Command::PauseQueue).unwrap();
        session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.join("a.txt").to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        std::thread::sleep(Duration::from_millis(200));
        assert!(!dst_dir.join("a.txt").exists());
        session.execute(Command::ResumeQueue).unwrap();
        wait_finished(&rx, 1);
        assert!(dst_dir.join("a.txt").exists());
    }

    #[test]
    fn pause_mid_transfer_stalls_then_resume_completes() {
        let src_dir = temp_dir("pause-mid-src");
        let dst_dir = temp_dir("pause-mid-dst");
        // 2 MiB at 512 KB/s takes ~4s throttled: plenty of room to
        // pause in the middle and observe the stall.
        std::fs::write(src_dir.join("a.bin"), vec![9u8; 2 * 1024 * 1024]).unwrap();
        let (session, rx) = Session::new();
        session
            .execute(Command::SetSpeedLimit { kbps: Some(512) })
            .unwrap();
        session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.join("a.bin").to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        // Wait until bytes are actually flowing, then pause.
        loop {
            let event = rx.recv_timeout(Duration::from_secs(10)).unwrap();
            if matches!(event, Event::TaskProgress { transferred, .. } if transferred > 0) {
                break;
            }
        }
        session.execute(Command::PauseQueue).unwrap();
        // Let the in-flight chunk land, then transferred must not move.
        std::thread::sleep(Duration::from_millis(300));
        let stalled_at = session.tasks()[0].transferred;
        assert!(stalled_at > 0 && stalled_at < 2 * 1024 * 1024);
        std::thread::sleep(Duration::from_millis(600));
        assert_eq!(
            session.tasks()[0].transferred,
            stalled_at,
            "transferred advanced while paused"
        );
        assert_eq!(session.tasks()[0].status, TaskStatus::Running);
        session.execute(Command::ResumeQueue).unwrap();
        wait_finished(&rx, 1);
        assert_eq!(
            std::fs::read(dst_dir.join("a.bin")).unwrap(),
            vec![9u8; 2 * 1024 * 1024],
            "resumed transfer must not lose or corrupt data"
        );
    }

    #[test]
    fn pause_is_queue_level_and_blocks_following_tasks() {
        // User report: 10 ADB files, pause during the first, but files
        // 2, 3, 4 kept transferring. Pause must hold the whole queue:
        // current task stalls and no following task starts.
        let src_dir = temp_dir("pause-queue-src");
        let dst_dir = temp_dir("pause-queue-dst");
        for name in ["a.bin", "b.bin", "c.bin"] {
            std::fs::write(src_dir.join(name), vec![9u8; 1024 * 1024]).unwrap();
        }
        let (session, rx) = Session::new();
        session
            .execute(Command::SetSpeedLimit { kbps: Some(512) })
            .unwrap();
        for name in ["a.bin", "b.bin", "c.bin"] {
            session
                .execute(Command::EnqueueCopy {
                    src: Location::local(src_dir.join(name).to_string_lossy()),
                    dst_dir: Location::local(dst_dir.to_string_lossy()),
                    dst_name: None,
                })
                .unwrap();
        }
        loop {
            let event = rx.recv_timeout(Duration::from_secs(10)).unwrap();
            if matches!(event, Event::TaskProgress { transferred, .. } if transferred > 0) {
                break;
            }
        }
        session.execute(Command::PauseQueue).unwrap();
        std::thread::sleep(Duration::from_millis(800));
        let tasks = session.tasks();
        assert_eq!(tasks[0].status, TaskStatus::Running);
        assert_eq!(tasks[1].status, TaskStatus::Queued);
        assert_eq!(tasks[2].status, TaskStatus::Queued);
        assert!(!dst_dir.join("b.bin").exists());
        assert!(!dst_dir.join("c.bin").exists());
        session.execute(Command::ResumeQueue).unwrap();
        wait_finished(&rx, 3);
        for name in ["a.bin", "b.bin", "c.bin"] {
            assert_eq!(
                std::fs::read(dst_dir.join(name)).unwrap().len(),
                1024 * 1024
            );
        }
    }

    #[test]
    fn cancel_while_paused_mid_transfer_ends_task() {
        let src_dir = temp_dir("pause-cancel-src");
        let dst_dir = temp_dir("pause-cancel-dst");
        std::fs::write(src_dir.join("a.bin"), vec![9u8; 2 * 1024 * 1024]).unwrap();
        let (session, rx) = Session::new();
        session
            .execute(Command::SetSpeedLimit { kbps: Some(512) })
            .unwrap();
        let ids = session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.join("a.bin").to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        loop {
            let event = rx.recv_timeout(Duration::from_secs(10)).unwrap();
            if matches!(event, Event::TaskProgress { transferred, .. } if transferred > 0) {
                break;
            }
        }
        session.execute(Command::PauseQueue).unwrap();
        std::thread::sleep(Duration::from_millis(200));
        session.execute(Command::CancelTask { id: ids[0] }).unwrap();
        // The blocked pause wait must wake and end the task cancelled,
        // without needing a resume first.
        loop {
            let event = rx.recv_timeout(Duration::from_secs(10)).unwrap();
            if matches!(event, Event::TaskCancelled { .. }) {
                break;
            }
        }
        assert_eq!(session.tasks()[0].status, TaskStatus::Cancelled);
    }

    #[test]
    fn queued_tasks_reorder_with_move_task() {
        let src_dir = temp_dir("reorder-src");
        let dst_dir = temp_dir("reorder-dst");
        for name in ["a.txt", "b.txt", "c.txt"] {
            std::fs::write(src_dir.join(name), b"data").unwrap();
        }
        let (session, rx) = Session::new();
        session.execute(Command::PauseQueue).unwrap();
        let mut ids = Vec::new();
        for name in ["a.txt", "b.txt", "c.txt"] {
            ids.extend(
                session
                    .execute(Command::EnqueueCopy {
                        src: Location::local(src_dir.join(name).to_string_lossy()),
                        dst_dir: Location::local(dst_dir.to_string_lossy()),
                        dst_name: None,
                    })
                    .unwrap(),
            );
        }
        // c up twice -> c, a, b. Moving the head up is a no-op.
        session
            .execute(Command::MoveTask {
                id: ids[2],
                up: true,
            })
            .unwrap();
        session
            .execute(Command::MoveTask {
                id: ids[2],
                up: true,
            })
            .unwrap();
        session
            .execute(Command::MoveTask {
                id: ids[2],
                up: true,
            })
            .unwrap();
        let order: Vec<TaskId> = session
            .tasks()
            .iter()
            .filter(|t| t.status == TaskStatus::Queued)
            .map(|t| t.id)
            .collect();
        assert_eq!(order, vec![ids[2], ids[0], ids[1]]);
        // b down past the tail is a no-op too.
        session
            .execute(Command::MoveTask {
                id: ids[1],
                up: false,
            })
            .unwrap();
        session.execute(Command::ResumeQueue).unwrap();
        wait_finished(&rx, 3);
        for name in ["a.txt", "b.txt", "c.txt"] {
            assert!(dst_dir.join(name).exists());
        }
    }

    #[test]
    fn dst_name_renames_destination() {
        let src_dir = temp_dir("rename-src");
        let dst_dir = temp_dir("rename-dst");
        std::fs::write(src_dir.join("a.txt"), b"data").unwrap();
        let (session, rx) = Session::new();
        session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.join("a.txt").to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: Some("a (1).txt".into()),
            })
            .unwrap();
        wait_finished(&rx, 1);
        assert!(dst_dir.join("a (1).txt").exists());
        assert!(!dst_dir.join("a.txt").exists());
    }

    #[test]
    fn speed_limit_throttles_transfer() {
        let src_dir = temp_dir("limit-src");
        let dst_dir = temp_dir("limit-dst");
        std::fs::write(src_dir.join("a.bin"), vec![7u8; 200_000]).unwrap();
        let (session, rx) = Session::new();
        // 256 KB/s for 200_000 bytes must take at least ~0.6s of
        // throttling (unthrottled local copy finishes in ms).
        session
            .execute(Command::SetSpeedLimit { kbps: Some(256) })
            .unwrap();
        let started = std::time::Instant::now();
        session
            .execute(Command::EnqueueCopy {
                src: Location::local(src_dir.join("a.bin").to_string_lossy()),
                dst_dir: Location::local(dst_dir.to_string_lossy()),
                dst_name: None,
            })
            .unwrap();
        wait_finished(&rx, 1);
        assert!(
            started.elapsed() >= Duration::from_millis(600),
            "throttled copy finished too fast: {:?}",
            started.elapsed()
        );
        assert_eq!(std::fs::read(dst_dir.join("a.bin")).unwrap().len(), 200_000);
    }
}
