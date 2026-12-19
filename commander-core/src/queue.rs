//! Sequential transfer queue: one worker thread, tasks run in enqueue
//! order (Total Commander F2 Queue semantics). Progress is reported per
//! chunk from the backend; cancellation is checked at chunk boundaries.

use crate::backend::backend_for;
use crate::model::{
    CoreError, CoreResult, Endpoint, Event, Location, TaskId, TaskKind, TaskSnapshot, TaskStatus,
};
use std::collections::{HashMap, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc, Condvar, Mutex};

struct QueuedTask {
    snapshot: TaskSnapshot,
    cancel: Arc<AtomicBool>,
}

struct Inner {
    pending: VecDeque<QueuedTask>,
    history: Vec<TaskSnapshot>,
    paused: bool,
    shutdown: bool,
}

pub struct TransferQueue {
    inner: Arc<(Mutex<Inner>, Condvar)>,
    cancels: Arc<Mutex<HashMap<TaskId, Arc<AtomicBool>>>>,
    events: mpsc::Sender<Event>,
    next_id: Arc<Mutex<TaskId>>,
    worker: Option<std::thread::JoinHandle<()>>,
}

impl TransferQueue {
    pub fn new(events: mpsc::Sender<Event>) -> Self {
        let inner = Arc::new((
            Mutex::new(Inner {
                pending: VecDeque::new(),
                history: Vec::new(),
                paused: false,
                shutdown: false,
            }),
            Condvar::new(),
        ));
        let worker = {
            let inner = Arc::clone(&inner);
            let events = events.clone();
            std::thread::spawn(move || worker_loop(inner, events))
        };
        Self {
            inner,
            cancels: Arc::new(Mutex::new(HashMap::new())),
            events,
            next_id: Arc::new(Mutex::new(1)),
            worker: Some(worker),
        }
    }

    pub fn enqueue(&self, kind: TaskKind) -> TaskId {
        let id = {
            let mut next = self.next_id.lock().unwrap();
            let id = *next;
            *next += 1;
            id
        };
        let snapshot = TaskSnapshot {
            id,
            kind,
            status: TaskStatus::Queued,
            transferred: 0,
            total: None,
        };
        let cancel = Arc::new(AtomicBool::new(false));
        self.cancels.lock().unwrap().insert(id, Arc::clone(&cancel));
        {
            let (lock, cvar) = &*self.inner;
            lock.lock().unwrap().pending.push_back(QueuedTask {
                snapshot: snapshot.clone(),
                cancel,
            });
            cvar.notify_one();
        }
        let _ = self.events.send(Event::TaskQueued(snapshot));
        id
    }

    pub fn cancel(&self, id: TaskId) {
        if let Some(flag) = self.cancels.lock().unwrap().get(&id) {
            flag.store(true, Ordering::SeqCst);
        }
        // Queued (not yet running) tasks are dropped immediately.
        let (lock, _) = &*self.inner;
        let mut inner = lock.lock().unwrap();
        if let Some(pos) = inner.pending.iter().position(|t| t.snapshot.id == id) {
            let mut task = inner.pending.remove(pos).unwrap();
            task.snapshot.status = TaskStatus::Cancelled;
            inner.history.push(task.snapshot);
            drop(inner);
            let _ = self.events.send(Event::TaskCancelled { id });
        }
    }

    pub fn pause(&self) {
        let (lock, _) = &*self.inner;
        lock.lock().unwrap().paused = true;
        let _ = self.events.send(Event::QueuePaused);
    }

    pub fn resume(&self) {
        let (lock, cvar) = &*self.inner;
        lock.lock().unwrap().paused = false;
        cvar.notify_one();
        let _ = self.events.send(Event::QueueResumed);
    }

    pub fn snapshot(&self) -> Vec<TaskSnapshot> {
        let (lock, _) = &*self.inner;
        let inner = lock.lock().unwrap();
        inner
            .history
            .iter()
            .cloned()
            .chain(inner.pending.iter().map(|t| t.snapshot.clone()))
            .collect()
    }
}

impl Drop for TransferQueue {
    fn drop(&mut self) {
        {
            let (lock, cvar) = &*self.inner;
            lock.lock().unwrap().shutdown = true;
            cvar.notify_one();
        }
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

fn worker_loop(inner: Arc<(Mutex<Inner>, Condvar)>, events: mpsc::Sender<Event>) {
    loop {
        let task = {
            let (lock, cvar) = &*inner;
            let mut guard = lock.lock().unwrap();
            loop {
                if guard.shutdown {
                    return;
                }
                if !guard.paused {
                    if let Some(task) = guard.pending.pop_front() {
                        break task;
                    }
                }
                guard = cvar.wait(guard).unwrap();
            }
        };
        run_task(task, &inner, &events);
    }
}

fn run_task(
    mut task: QueuedTask,
    inner: &Arc<(Mutex<Inner>, Condvar)>,
    events: &mpsc::Sender<Event>,
) {
    let id = task.snapshot.id;
    task.snapshot.status = TaskStatus::Running;
    let _ = events.send(Event::TaskStarted { id });

    let cancel = Arc::clone(&task.cancel);
    let events_progress = events.clone();
    let mut progress = |transferred: u64, total: Option<u64>| -> bool {
        let _ = events_progress.send(Event::TaskProgress {
            id,
            transferred,
            total,
        });
        !cancel.load(Ordering::SeqCst)
    };

    // A panic inside a backend (e.g. radb on a dropped device) must fail
    // this task, not kill the worker and stall the whole queue silently.
    let kind = task.snapshot.kind.clone();
    let result = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        execute(&kind, &mut progress)
    })) {
        Ok(result) => result,
        Err(payload) => Err(crate::model::CoreError(format!(
            "transfer panicked: {}",
            payload
                .downcast_ref::<&str>()
                .map(|s| s.to_string())
                .or_else(|| payload.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "unknown".into())
        ))),
    };
    match result {
        Ok((transferred, total)) => {
            task.snapshot.transferred = transferred;
            task.snapshot.total = total;
            task.snapshot.status = TaskStatus::Finished;
            let _ = events.send(Event::TaskFinished { id });
        }
        Err(e) if e.0 == "cancelled" || cancel.load(Ordering::SeqCst) => {
            task.snapshot.status = TaskStatus::Cancelled;
            let _ = events.send(Event::TaskCancelled { id });
        }
        Err(e) => {
            task.snapshot.status = TaskStatus::Failed(e.0.clone());
            let _ = events.send(Event::TaskFailed { id, message: e.0 });
        }
    }
    let (lock, _) = &**inner;
    lock.lock().unwrap().history.push(task.snapshot);
}

fn execute(
    kind: &TaskKind,
    progress: &mut (dyn FnMut(u64, Option<u64>) -> bool + Send),
) -> CoreResult<(u64, Option<u64>)> {
    match kind {
        TaskKind::Mkdir { dst } => {
            backend_for(&dst.endpoint).mkdir(&dst.path)?;
            Ok((0, Some(0)))
        }
        TaskKind::Copy { src, dst } => copy(src, dst, progress),
        TaskKind::Move { src, dst } => {
            let result = copy(src, dst, progress)?;
            backend_for(&src.endpoint).delete(&src.path)?;
            Ok(result)
        }
        TaskKind::Delete { target } => {
            backend_for(&target.endpoint).delete(&target.path)?;
            Ok((0, Some(0)))
        }
    }
}

fn copy(
    src: &Location,
    dst: &Location,
    progress: &mut (dyn FnMut(u64, Option<u64>) -> bool + Send),
) -> CoreResult<(u64, Option<u64>)> {
    let mut last = (0u64, None);
    let mut tracking = |transferred: u64, total: Option<u64>| -> bool {
        last = (transferred, total);
        progress(transferred, total)
    };
    match (&src.endpoint, &dst.endpoint) {
        (Endpoint::Local, Endpoint::Local) => {
            backend_for(&src.endpoint).download(
                &src.path,
                &PathBuf::from(&dst.path),
                &mut tracking,
            )?;
        }
        (Endpoint::Local, Endpoint::Adb { .. }) => {
            backend_for(&dst.endpoint).upload(
                &PathBuf::from(&src.path),
                &dst.path,
                &mut tracking,
            )?;
        }
        (Endpoint::Adb { .. }, Endpoint::Local) => {
            backend_for(&src.endpoint).download(
                &src.path,
                &PathBuf::from(&dst.path),
                &mut tracking,
            )?;
        }
        (Endpoint::Adb { .. }, Endpoint::Adb { .. }) => {
            // Device-to-device goes through a local temp file.
            let tmp = std::env::temp_dir().join(format!(
                "commander-core-{}-{}",
                std::process::id(),
                dst.path.rsplit('/').next().unwrap_or("tmp")
            ));
            let result = (|| -> CoreResult<()> {
                backend_for(&src.endpoint).download(&src.path, &tmp, &mut tracking)?;
                backend_for(&dst.endpoint).upload(&tmp, &dst.path, &mut tracking)?;
                Ok(())
            })();
            let _ = std::fs::remove_file(&tmp);
            result?;
        }
    }
    if last.1.is_none() {
        last.1 = Some(last.0);
    }
    Ok(last)
}

impl From<CoreError> for String {
    fn from(e: CoreError) -> String {
        e.0
    }
}
