//! Sequential transfer queue: one worker thread, tasks run in enqueue
//! order (Total Commander F2 Queue semantics). Progress is reported per
//! chunk from the backend; cancellation is checked at chunk boundaries.

use crate::backend::backend_for;
use crate::model::{
    CoreError, CoreResult, Endpoint, Event, Location, TaskId, TaskKind, TaskSnapshot, TaskStatus,
};
use std::collections::{HashMap, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

struct QueuedTask {
    snapshot: TaskSnapshot,
    cancel: Arc<AtomicBool>,
}

struct Inner {
    pending: VecDeque<QueuedTask>,
    /// Snapshot of the task the worker is running right now, so
    /// `snapshot()` (and a UI refresh) never loses it mid-transfer.
    running: Option<TaskSnapshot>,
    history: Vec<TaskSnapshot>,
    paused: bool,
    shutdown: bool,
}

pub struct TransferQueue {
    inner: Arc<(Mutex<Inner>, Condvar)>,
    cancels: Arc<Mutex<HashMap<TaskId, Arc<AtomicBool>>>>,
    events: mpsc::Sender<Event>,
    /// Throughput cap in bytes/sec; 0 = unlimited. Shared with the
    /// worker so the UI can change it mid-transfer.
    speed_limit: Arc<AtomicU64>,
    next_id: Arc<Mutex<TaskId>>,
    worker: Option<std::thread::JoinHandle<()>>,
}

impl TransferQueue {
    pub fn new(events: mpsc::Sender<Event>) -> Self {
        let inner = Arc::new((
            Mutex::new(Inner {
                pending: VecDeque::new(),
                running: None,
                history: Vec::new(),
                paused: false,
                shutdown: false,
            }),
            Condvar::new(),
        ));
        let speed_limit = Arc::new(AtomicU64::new(0));
        let worker = {
            let inner = Arc::clone(&inner);
            let events = events.clone();
            let speed_limit = Arc::clone(&speed_limit);
            std::thread::spawn(move || worker_loop(inner, events, speed_limit))
        };
        Self {
            inner,
            cancels: Arc::new(Mutex::new(HashMap::new())),
            events,
            speed_limit,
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
        // Wake a progress callback blocked in the pause wait so the
        // running task observes the cancel instead of hanging paused.
        let (_, cvar) = &*self.inner;
        cvar.notify_all();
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
        // notify_all: both the worker (next task) and a progress
        // callback blocked mid-transfer (pause wait) must wake.
        cvar.notify_all();
        let _ = self.events.send(Event::QueueResumed);
    }

    /// Swap a queued task with its neighbour (BTM +/-). No-op for
    /// running/finished tasks and at either end of the pending list.
    pub fn move_task(&self, id: TaskId, up: bool) {
        let (lock, _) = &*self.inner;
        let mut inner = lock.lock().unwrap();
        let Some(pos) = inner.pending.iter().position(|t| t.snapshot.id == id) else {
            return;
        };
        let other = if up {
            pos.checked_sub(1)
        } else if pos + 1 < inner.pending.len() {
            Some(pos + 1)
        } else {
            None
        };
        if let Some(other) = other {
            inner.pending.swap(pos, other);
        }
    }

    pub fn set_speed_limit(&self, kbps: Option<u64>) {
        self.speed_limit
            .store(kbps.unwrap_or(0).saturating_mul(1024), Ordering::SeqCst);
    }

    pub fn snapshot(&self) -> Vec<TaskSnapshot> {
        let (lock, _) = &*self.inner;
        let inner = lock.lock().unwrap();
        inner
            .history
            .iter()
            .cloned()
            .chain(inner.running.iter().cloned())
            .chain(inner.pending.iter().map(|t| t.snapshot.clone()))
            .collect()
    }
}

impl Drop for TransferQueue {
    fn drop(&mut self) {
        {
            let (lock, cvar) = &*self.inner;
            lock.lock().unwrap().shutdown = true;
            cvar.notify_all();
        }
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

fn worker_loop(
    inner: Arc<(Mutex<Inner>, Condvar)>,
    events: mpsc::Sender<Event>,
    speed_limit: Arc<AtomicU64>,
) {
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
        run_task(task, &inner, &events, &speed_limit);
    }
}

fn run_task(
    mut task: QueuedTask,
    inner: &Arc<(Mutex<Inner>, Condvar)>,
    events: &mpsc::Sender<Event>,
    speed_limit: &Arc<AtomicU64>,
) {
    let id = task.snapshot.id;
    task.snapshot.status = TaskStatus::Running;
    {
        let (lock, _) = &**inner;
        lock.lock().unwrap().running = Some(task.snapshot.clone());
    }
    let _ = events.send(Event::TaskStarted { id });

    let cancel = Arc::clone(&task.cancel);
    let events_progress = events.clone();
    let inner_progress = Arc::clone(inner);
    let speed_limit = Arc::clone(speed_limit);
    // Throttle state: earliest instant the next chunk may proceed,
    // advanced by (chunk bytes / limit) after every progress report.
    let mut throttle_until: Option<Instant> = None;
    let mut last_transferred: u64 = 0;
    let mut progress = |transferred: u64, total: Option<u64>| -> bool {
        {
            let (lock, _) = &*inner_progress;
            if let Some(running) = &mut lock.lock().unwrap().running {
                if running.id == id {
                    running.transferred = transferred;
                    running.total = total.or(running.total);
                }
            }
        }
        let _ = events_progress.send(Event::TaskProgress {
            id,
            transferred,
            total,
        });
        // Pause mid-transfer: block at this chunk boundary until
        // resumed. This is the only pause mechanism every backend
        // shares (local chunked copy and ADB sync push/pull alike):
        // the callback simply does not return, so no further chunk is
        // read or written and no data is lost. For ADB the socket
        // stays open idle; the opt-in transfer I/O timeout applies per
        // read/write call, not while blocked here, so a long pause
        // does not trip it. Cancel/shutdown wake the wait.
        {
            let (lock, cvar) = &*inner_progress;
            let mut guard = lock.lock().unwrap();
            let was_paused = guard.paused;
            while guard.paused && !guard.shutdown {
                if cancel.load(Ordering::SeqCst) {
                    return false;
                }
                let (g, _) = cvar.wait_timeout(guard, Duration::from_millis(50)).unwrap();
                guard = g;
            }
            if cancel.load(Ordering::SeqCst) {
                return false;
            }
            if was_paused {
                // Do not let the throttle charge the paused duration.
                throttle_until = None;
                last_transferred = transferred;
            }
        }
        let limit = speed_limit.load(Ordering::SeqCst);
        if limit > 0 {
            let delta = transferred.saturating_sub(last_transferred);
            let delay = Duration::from_secs_f64(delta as f64 / limit as f64);
            let start = throttle_until
                .map(|until| until.max(Instant::now()))
                .unwrap_or_else(Instant::now);
            let until = start + delay;
            throttle_until = Some(until);
            // Sleep in slices so cancel/pause stay responsive.
            while Instant::now() < until {
                if cancel.load(Ordering::SeqCst) {
                    return false;
                }
                std::thread::sleep((until - Instant::now()).min(Duration::from_millis(50)));
            }
        } else {
            throttle_until = None;
        }
        last_transferred = transferred;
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
    let mut guard = lock.lock().unwrap();
    guard.running = None;
    guard.history.push(task.snapshot);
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
