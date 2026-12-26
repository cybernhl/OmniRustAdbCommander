//! MTP backend over WPD (Windows Portable Devices). Windows only; other
//! platforms get a stub that reports unsupported (Mac/Linux MTP is
//! deferred, see docs/MTP-SPEC.md).
//!
//! WPD is a COM API whose objects must not be touched from arbitrary
//! threads, so every operation is serialized onto one dedicated STA
//! thread that owns the device sessions and the path -> object ID
//! caches. Callers keep the core's synchronous boundary; transfer
//! progress uses a handshake channel so the caller's progress sink
//! (pause/cancel) still blocks at chunk boundaries exactly like ADB.

use crate::backend::{Backend, ProgressSink};
use crate::model::{CoreError, CoreResult, DeviceInfo, FileEntry};
use std::path::Path;

pub struct MtpBackend {
    pub device_id: String,
}

#[cfg(not(windows))]
mod imp {
    use super::*;

    fn unsupported<T>() -> CoreResult<T> {
        Err(CoreError(
            "MTP is only supported on Windows (WPD); use ADB on this platform".into(),
        ))
    }

    pub fn list_mtp_devices() -> CoreResult<Vec<DeviceInfo>> {
        Ok(Vec::new())
    }

    impl Backend for MtpBackend {
        fn list(&self, _path: &str) -> CoreResult<Vec<FileEntry>> {
            unsupported()
        }
        fn stat(&self, _path: &str) -> CoreResult<FileEntry> {
            unsupported()
        }
        fn mkdir(&self, _path: &str) -> CoreResult<()> {
            unsupported()
        }
        fn delete(&self, _path: &str) -> CoreResult<()> {
            unsupported()
        }
        fn rename(&self, _old: &str, _new: &str) -> CoreResult<()> {
            unsupported()
        }
        fn download(&self, _path: &str, _local: &Path, _progress: ProgressSink) -> CoreResult<()> {
            unsupported()
        }
        fn upload(&self, _local: &Path, _path: &str, _progress: ProgressSink) -> CoreResult<()> {
            unsupported()
        }
    }
}

#[cfg(windows)]
mod imp {
    use super::*;
    use std::collections::HashMap;
    use std::io::{Read, Write};
    use std::sync::mpsc::{channel, Receiver, Sender};
    use std::sync::OnceLock;
    use windows::core::{Interface, GUID, PCWSTR, PWSTR};
    use windows::Win32::Devices::PortableDevices::*;
    use windows::Win32::Foundation::PROPERTYKEY;
    use windows::Win32::System::Com::StructuredStorage::PROPVARIANT;
    use windows::Win32::System::Com::{
        CoCreateInstance, CoInitializeEx, CoTaskMemFree, IStream, CLSCTX_INPROC_SERVER,
        COINIT_APARTMENTTHREADED, STGC,
    };
    use windows::Win32::System::Variant::VT_LPWSTR;

    fn err<T>(context: &str, e: windows::core::Error) -> CoreResult<T> {
        Err(CoreError(format!("MTP {context}: {e}")))
    }

    fn wide(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    /// Take ownership of a CoTaskMem-allocated PWSTR returned by WPD.
    unsafe fn take_pwstr(p: PWSTR) -> String {
        if p.is_null() {
            return String::new();
        }
        let s = p.to_string().unwrap_or_default();
        CoTaskMemFree(Some(p.0 as *const _));
        s
    }

    // ---- job plumbing to the STA thread ----

    type Reply<T> = Sender<CoreResult<T>>;
    /// (transferred, total) progress; worker waits for the ack bool
    /// (false = cancel) so pause in the caller's sink stalls the
    /// transfer at a chunk boundary, same contract as ADB.
    type ProgressTx = Sender<(u64, Option<u64>)>;
    type AckRx = Receiver<bool>;

    enum Job {
        ListDevices(Reply<Vec<DeviceInfo>>),
        List {
            device_id: String,
            path: String,
            reply: Reply<Vec<FileEntry>>,
        },
        Stat {
            device_id: String,
            path: String,
            reply: Reply<FileEntry>,
        },
        Mkdir {
            device_id: String,
            path: String,
            reply: Reply<()>,
        },
        Delete {
            device_id: String,
            path: String,
            reply: Reply<()>,
        },
        Rename {
            device_id: String,
            old: String,
            new: String,
            reply: Reply<()>,
        },
        Download {
            device_id: String,
            path: String,
            local: std::path::PathBuf,
            progress: ProgressTx,
            ack: AckRx,
            reply: Reply<()>,
        },
        Upload {
            device_id: String,
            local: std::path::PathBuf,
            path: String,
            progress: ProgressTx,
            ack: AckRx,
            reply: Reply<()>,
        },
    }

    fn worker() -> &'static Sender<Job> {
        static TX: OnceLock<Sender<Job>> = OnceLock::new();
        TX.get_or_init(|| {
            let (tx, rx) = channel::<Job>();
            std::thread::spawn(move || {
                unsafe {
                    let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
                }
                let mut sessions: HashMap<String, Session> = HashMap::new();
                while let Ok(job) = rx.recv() {
                    // A panicking job must not kill the STA thread and
                    // wedge every later MTP operation.
                    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                        run_job(&mut sessions, job)
                    }));
                }
            });
            tx
        })
    }

    fn call<T>(make: impl FnOnce(Reply<T>) -> Job) -> CoreResult<T> {
        let (tx, rx) = channel();
        worker()
            .send(make(tx))
            .map_err(|_| CoreError("MTP worker thread is gone".into()))?;
        rx.recv()
            .map_err(|_| CoreError("MTP worker dropped the request".into()))?
    }

    fn call_transfer(
        progress: ProgressSink,
        make: impl FnOnce(ProgressTx, AckRx, Reply<()>) -> Job,
    ) -> CoreResult<()> {
        let (ptx, prx) = channel::<(u64, Option<u64>)>();
        let (atx, arx) = channel::<bool>();
        let (rtx, rrx) = channel();
        worker()
            .send(make(ptx, arx, rtx))
            .map_err(|_| CoreError("MTP worker thread is gone".into()))?;
        // Forward progress until the worker finishes; the sink may
        // block (pause), which stalls the worker at its chunk boundary.
        loop {
            match prx.recv_timeout(std::time::Duration::from_millis(50)) {
                Ok((done, total)) => {
                    let keep_going = progress(done, total);
                    let _ = atx.send(keep_going);
                }
                Err(std::sync::mpsc::RecvTimeoutError::Timeout) => {
                    if let Ok(result) = rrx.try_recv() {
                        return result;
                    }
                }
                Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => {
                    return rrx
                        .recv()
                        .map_err(|_| CoreError("MTP worker dropped the request".into()))?;
                }
            }
        }
    }

    pub fn list_mtp_devices() -> CoreResult<Vec<DeviceInfo>> {
        call(Job::ListDevices)
    }

    impl Backend for MtpBackend {
        fn list(&self, path: &str) -> CoreResult<Vec<FileEntry>> {
            let device_id = self.device_id.clone();
            let path = path.to_string();
            call(|reply| Job::List {
                device_id,
                path,
                reply,
            })
        }
        fn stat(&self, path: &str) -> CoreResult<FileEntry> {
            let device_id = self.device_id.clone();
            let path = path.to_string();
            call(|reply| Job::Stat {
                device_id,
                path,
                reply,
            })
        }
        fn mkdir(&self, path: &str) -> CoreResult<()> {
            let device_id = self.device_id.clone();
            let path = path.to_string();
            call(|reply| Job::Mkdir {
                device_id,
                path,
                reply,
            })
        }
        fn delete(&self, path: &str) -> CoreResult<()> {
            let device_id = self.device_id.clone();
            let path = path.to_string();
            call(|reply| Job::Delete {
                device_id,
                path,
                reply,
            })
        }
        fn rename(&self, old: &str, new: &str) -> CoreResult<()> {
            let device_id = self.device_id.clone();
            let (old, new) = (old.to_string(), new.to_string());
            call(|reply| Job::Rename {
                device_id,
                old,
                new,
                reply,
            })
        }
        fn download(&self, path: &str, local: &Path, progress: ProgressSink) -> CoreResult<()> {
            let device_id = self.device_id.clone();
            let path = path.to_string();
            let local = local.to_path_buf();
            call_transfer(progress, |progress, ack, reply| Job::Download {
                device_id,
                path,
                local,
                progress,
                ack,
                reply,
            })
        }
        fn upload(&self, local: &Path, path: &str, progress: ProgressSink) -> CoreResult<()> {
            let device_id = self.device_id.clone();
            let path = path.to_string();
            let local = local.to_path_buf();
            call_transfer(progress, |progress, ack, reply| Job::Upload {
                device_id,
                local,
                path,
                progress,
                ack,
                reply,
            })
        }
    }

    // ---- WPD session (STA thread only) ----

    struct Session {
        _device: IPortableDevice,
        content: IPortableDeviceContent,
        /// Normalized path ("/Internal storage/DCIM") -> object ID.
        /// Invalidated wholesale on resolve failure and rebuilt.
        cache: HashMap<String, String>,
    }

    fn open_session(device_id: &str) -> CoreResult<Session> {
        unsafe {
            let device: IPortableDevice =
                match CoCreateInstance(&PortableDevice, None, CLSCTX_INPROC_SERVER) {
                    Ok(d) => d,
                    Err(e) => return err("create device", e),
                };
            let client_info: IPortableDeviceValues =
                match CoCreateInstance(&PortableDeviceValues, None, CLSCTX_INPROC_SERVER) {
                    Ok(v) => v,
                    Err(e) => return err("create client info", e),
                };
            let _ = client_info.SetStringValue(
                &WPD_CLIENT_NAME,
                PCWSTR(wide("OmniRustAdbCommander").as_ptr()),
            );
            let _ = client_info.SetUnsignedIntegerValue(&WPD_CLIENT_MAJOR_VERSION, 1);
            let id_wide = wide(device_id);
            if let Err(e) = device.Open(PCWSTR(id_wide.as_ptr()), &client_info) {
                return err(
                    "open device (unplug/replug, unlock phone, pick File transfer)",
                    e,
                );
            }
            let content = match device.Content() {
                Ok(c) => c,
                Err(e) => return err("device content", e),
            };
            Ok(Session {
                _device: device,
                content,
                cache: HashMap::new(),
            })
        }
    }

    fn session_for<'a>(
        sessions: &'a mut HashMap<String, Session>,
        device_id: &str,
    ) -> CoreResult<&'a mut Session> {
        if !sessions.contains_key(device_id) {
            let session = open_session(device_id)?;
            sessions.insert(device_id.to_string(), session);
        }
        Ok(sessions.get_mut(device_id).unwrap())
    }

    fn run_job(sessions: &mut HashMap<String, Session>, job: Job) {
        match job {
            Job::ListDevices(reply) => {
                let _ = reply.send(list_devices());
            }
            Job::List {
                device_id,
                path,
                reply,
            } => {
                let _ = reply.send(session_for(sessions, &device_id).and_then(|s| s.list(&path)));
            }
            Job::Stat {
                device_id,
                path,
                reply,
            } => {
                let _ = reply.send(session_for(sessions, &device_id).and_then(|s| s.stat(&path)));
            }
            Job::Mkdir {
                device_id,
                path,
                reply,
            } => {
                let _ = reply.send(session_for(sessions, &device_id).and_then(|s| s.mkdir(&path)));
            }
            Job::Delete {
                device_id,
                path,
                reply,
            } => {
                let _ = reply.send(session_for(sessions, &device_id).and_then(|s| s.delete(&path)));
            }
            Job::Rename {
                device_id,
                old,
                new,
                reply,
            } => {
                let _ = reply
                    .send(session_for(sessions, &device_id).and_then(|s| s.rename(&old, &new)));
            }
            Job::Download {
                device_id,
                path,
                local,
                progress,
                ack,
                reply,
            } => {
                let result = session_for(sessions, &device_id)
                    .and_then(|s| s.download(&path, &local, &progress, &ack));
                let _ = reply.send(result);
            }
            Job::Upload {
                device_id,
                local,
                path,
                progress,
                ack,
                reply,
            } => {
                let result = session_for(sessions, &device_id)
                    .and_then(|s| s.upload(&local, &path, &progress, &ack));
                let _ = reply.send(result);
            }
        }
    }

    fn list_devices() -> CoreResult<Vec<DeviceInfo>> {
        unsafe {
            let manager: IPortableDeviceManager =
                match CoCreateInstance(&PortableDeviceManager, None, CLSCTX_INPROC_SERVER) {
                    Ok(m) => m,
                    Err(e) => return err("create device manager", e),
                };
            let _ = manager.RefreshDeviceList();
            let mut count: u32 = 0;
            // First call with null array reports the count.
            let _ = manager.GetDevices(std::ptr::null_mut(), &mut count);
            if count == 0 {
                return Ok(Vec::new());
            }
            let mut ids: Vec<PWSTR> = vec![PWSTR::null(); count as usize];
            if let Err(e) = manager.GetDevices(ids.as_mut_ptr(), &mut count) {
                return err("enumerate devices", e);
            }
            ids.truncate(count as usize);
            let mut out = Vec::new();
            for id in ids {
                let device_id = take_pwstr(id);
                if device_id.is_empty() {
                    continue;
                }
                let name = friendly_name(&manager, &device_id);
                out.push(DeviceInfo {
                    serial: device_id,
                    state: "device".into(),
                    transport: "mtp".into(),
                    name,
                });
            }
            Ok(out)
        }
    }

    unsafe fn friendly_name(manager: &IPortableDeviceManager, device_id: &str) -> String {
        let id_wide = wide(device_id);
        let mut len: u32 = 0;
        let _ = manager.GetDeviceFriendlyName(PCWSTR(id_wide.as_ptr()), PWSTR::null(), &mut len);
        if len == 0 {
            return String::new();
        }
        let mut buf = vec![0u16; len as usize];
        if manager
            .GetDeviceFriendlyName(PCWSTR(id_wide.as_ptr()), PWSTR(buf.as_mut_ptr()), &mut len)
            .is_err()
        {
            return String::new();
        }
        String::from_utf16_lossy(&buf)
            .trim_end_matches('\0')
            .to_string()
    }

    fn normalize(path: &str) -> String {
        let trimmed = path.trim_matches('/');
        if trimmed.is_empty() {
            "/".to_string()
        } else {
            format!("/{trimmed}")
        }
    }

    fn parent_and_name(path: &str) -> (String, String) {
        let path = normalize(path);
        match path.rfind('/') {
            Some(0) => ("/".to_string(), path[1..].to_string()),
            Some(i) => (path[..i].to_string(), path[i + 1..].to_string()),
            None => ("/".to_string(), path),
        }
    }

    struct ObjectProps {
        name: String,
        size: u64,
        is_dir: bool,
        modified: Option<u64>,
    }

    impl Session {
        fn properties(&self) -> CoreResult<IPortableDeviceProperties> {
            unsafe { self.content.Properties() }
                .map_err(|e| CoreError(format!("MTP properties: {e}")))
        }

        fn enum_children(&self, parent_id: &str) -> CoreResult<Vec<String>> {
            unsafe {
                let parent_wide = wide(parent_id);
                let enumerator = match self.content.EnumObjects(
                    0,
                    PCWSTR(parent_wide.as_ptr()),
                    None::<&IPortableDeviceValues>,
                ) {
                    Ok(e) => e,
                    Err(e) => return err("enumerate objects", e),
                };
                let mut out = Vec::new();
                loop {
                    let mut batch: Vec<PWSTR> = vec![PWSTR::null(); 32];
                    let mut fetched: u32 = 0;
                    let hr = enumerator.Next(&mut batch, &mut fetched);
                    if fetched == 0 {
                        break;
                    }
                    for id in batch.into_iter().take(fetched as usize) {
                        out.push(take_pwstr(id));
                    }
                    if hr.is_err() {
                        break;
                    }
                }
                Ok(out)
            }
        }

        fn object_props(&self, object_id: &str) -> CoreResult<ObjectProps> {
            unsafe {
                let keys: IPortableDeviceKeyCollection = match CoCreateInstance(
                    &PortableDeviceKeyCollection,
                    None,
                    CLSCTX_INPROC_SERVER,
                ) {
                    Ok(k) => k,
                    Err(e) => return err("create key collection", e),
                };
                for key in [
                    &WPD_OBJECT_ORIGINAL_FILE_NAME,
                    &WPD_OBJECT_NAME,
                    &WPD_OBJECT_SIZE,
                    &WPD_OBJECT_CONTENT_TYPE,
                    &WPD_OBJECT_DATE_MODIFIED,
                ] {
                    let _ = keys.Add(key);
                }
                let id_wide = wide(object_id);
                let values = match self
                    .properties()?
                    .GetValues(PCWSTR(id_wide.as_ptr()), &keys)
                {
                    Ok(v) => v,
                    Err(e) => return err("get object properties", e),
                };
                let name = values
                    .GetStringValue(&WPD_OBJECT_ORIGINAL_FILE_NAME)
                    .map(|p| take_pwstr(p))
                    .ok()
                    .filter(|n| !n.is_empty())
                    .or_else(|| {
                        values
                            .GetStringValue(&WPD_OBJECT_NAME)
                            .map(|p| take_pwstr(p))
                            .ok()
                    })
                    .unwrap_or_default();
                let size = values
                    .GetUnsignedLargeIntegerValue(&WPD_OBJECT_SIZE)
                    .unwrap_or(0);
                let content_type: GUID = values
                    .GetGuidValue(&WPD_OBJECT_CONTENT_TYPE)
                    .unwrap_or(GUID::zeroed());
                let is_dir = content_type == WPD_CONTENT_TYPE_FOLDER
                    || content_type == WPD_CONTENT_TYPE_FUNCTIONAL_OBJECT;
                let modified = values
                    .GetValue(&WPD_OBJECT_DATE_MODIFIED)
                    .ok()
                    .and_then(|v| propvariant_date_to_unix(&v));
                Ok(ObjectProps {
                    name,
                    size,
                    is_dir,
                    modified,
                })
            }
        }

        /// Resolve a normalized path to an object ID, walking from the
        /// device root and caching every level. On a cache miss that
        /// fails, the cache is dropped and resolution retried once
        /// (device replugged / renamed externally).
        fn resolve(&mut self, path: &str) -> CoreResult<String> {
            let path = normalize(path);
            if path == "/" {
                return Ok("DEVICE".to_string());
            }
            if let Some(id) = self.cache.get(&path) {
                return Ok(id.clone());
            }
            match self.resolve_uncached(&path) {
                Ok(id) => Ok(id),
                Err(_) => {
                    self.cache.clear();
                    self.resolve_uncached(&path)
                }
            }
        }

        fn resolve_uncached(&mut self, path: &str) -> CoreResult<String> {
            let mut parent_id = "DEVICE".to_string();
            let mut current = String::new();
            for component in path.trim_matches('/').split('/') {
                current = format!("{current}/{component}");
                if let Some(id) = self.cache.get(&current) {
                    parent_id = id.clone();
                    continue;
                }
                let children = self.enum_children(&parent_id)?;
                let mut found = None;
                for child_id in children {
                    let props = self.object_props(&child_id)?;
                    let child_path = format!(
                        "{current_parent}/{name}",
                        current_parent = parent_of(&current),
                        name = props.name
                    );
                    self.cache.insert(child_path, child_id.clone());
                    if props.name == component {
                        found = Some(child_id);
                    }
                }
                match found {
                    Some(id) => parent_id = id,
                    None => {
                        return Err(CoreError(format!(
                            "MTP path not found: {path} (component {component})"
                        )))
                    }
                }
            }
            Ok(parent_id)
        }

        fn list(&mut self, path: &str) -> CoreResult<Vec<FileEntry>> {
            let parent_id = self.resolve(path)?;
            let base = normalize(path);
            let mut out = Vec::new();
            for child_id in self.enum_children(&parent_id)? {
                let props = self.object_props(&child_id)?;
                if props.name.is_empty() {
                    continue;
                }
                let child_path = if base == "/" {
                    format!("/{}", props.name)
                } else {
                    format!("{base}/{}", props.name)
                };
                self.cache.insert(child_path, child_id);
                out.push(FileEntry {
                    is_hidden: props.name.starts_with('.'),
                    name: props.name,
                    size: if props.is_dir { 0 } else { props.size },
                    modified: props.modified,
                    is_dir: props.is_dir,
                });
            }
            out.sort_by(|a, b| b.is_dir.cmp(&a.is_dir).then(a.name.cmp(&b.name)));
            Ok(out)
        }

        fn stat(&mut self, path: &str) -> CoreResult<FileEntry> {
            let path = normalize(path);
            if path == "/" {
                return Ok(FileEntry {
                    name: "/".into(),
                    size: 0,
                    modified: None,
                    is_dir: true,
                    is_hidden: false,
                });
            }
            let object_id = self.resolve(&path)?;
            let props = self.object_props(&object_id)?;
            Ok(FileEntry {
                is_hidden: props.name.starts_with('.'),
                name: props.name,
                size: if props.is_dir { 0 } else { props.size },
                modified: props.modified,
                is_dir: props.is_dir,
            })
        }

        fn new_values(&self) -> CoreResult<IPortableDeviceValues> {
            unsafe { CoCreateInstance(&PortableDeviceValues, None, CLSCTX_INPROC_SERVER) }
                .map_err(|e| CoreError(format!("MTP create values: {e}")))
        }

        fn mkdir(&mut self, path: &str) -> CoreResult<()> {
            let (parent, name) = parent_and_name(path);
            if name.is_empty() {
                return Err(CoreError("MTP mkdir: empty name".into()));
            }
            // Already there counts as success (queue mkdir tasks are
            // idempotent for Local/Adb backends too).
            if self.resolve(path).is_ok() {
                return Ok(());
            }
            let parent_id = self.resolve(&parent)?;
            unsafe {
                let values = self.new_values()?;
                let parent_wide = wide(&parent_id);
                let name_wide = wide(&name);
                let _ = values.SetStringValue(&WPD_OBJECT_PARENT_ID, PCWSTR(parent_wide.as_ptr()));
                let _ = values.SetStringValue(&WPD_OBJECT_NAME, PCWSTR(name_wide.as_ptr()));
                let _ = values
                    .SetStringValue(&WPD_OBJECT_ORIGINAL_FILE_NAME, PCWSTR(name_wide.as_ptr()));
                let _ = values.SetGuidValue(&WPD_OBJECT_CONTENT_TYPE, &WPD_CONTENT_TYPE_FOLDER);
                let _ = values.SetGuidValue(&WPD_OBJECT_FORMAT, &WPD_OBJECT_FORMAT_PROPERTIES_ONLY);
                let mut object_id = PWSTR::null();
                match self
                    .content
                    .CreateObjectWithPropertiesOnly(&values, &mut object_id)
                {
                    Ok(()) => {
                        let id = take_pwstr(object_id);
                        self.cache.insert(normalize(path), id);
                        Ok(())
                    }
                    Err(e) => err("create folder", e),
                }
            }
        }

        fn delete_object(&mut self, object_id: &str) -> CoreResult<()> {
            unsafe {
                let collection: IPortableDevicePropVariantCollection = match CoCreateInstance(
                    &PortableDevicePropVariantCollection,
                    None,
                    CLSCTX_INPROC_SERVER,
                ) {
                    Ok(c) => c,
                    Err(e) => return err("create delete collection", e),
                };
                let id_wide = wide(object_id);
                let variant = lpwstr_variant(&id_wide);
                if let Err(e) = collection.Add(&*variant) {
                    return err("queue delete", e);
                }
                // The variant borrows id_wide; WPD copies it on Add.
                match self.content.Delete(
                    PORTABLE_DEVICE_DELETE_WITH_RECURSION.0 as u32,
                    &collection,
                    std::ptr::null_mut(),
                ) {
                    Ok(()) => Ok(()),
                    Err(e) => err("delete object", e),
                }
            }
        }

        fn delete(&mut self, path: &str) -> CoreResult<()> {
            let object_id = self.resolve(path)?;
            self.delete_object(&object_id)?;
            let prefix = format!("{}/", normalize(path));
            self.cache
                .retain(|p, _| p != &normalize(path) && !p.starts_with(&prefix));
            Ok(())
        }

        fn rename(&mut self, old: &str, new: &str) -> CoreResult<()> {
            let object_id = self.resolve(old)?;
            let (old_parent, _) = parent_and_name(old);
            let (new_parent, new_name) = parent_and_name(new);
            if old_parent != new_parent {
                // Move first, then rename in the destination folder.
                let dest_id = self.resolve(&new_parent)?;
                unsafe {
                    let collection: IPortableDevicePropVariantCollection = match CoCreateInstance(
                        &PortableDevicePropVariantCollection,
                        None,
                        CLSCTX_INPROC_SERVER,
                    ) {
                        Ok(c) => c,
                        Err(e) => return err("create move collection", e),
                    };
                    let id_wide = wide(&object_id);
                    let variant = lpwstr_variant(&id_wide);
                    if let Err(e) = collection.Add(&*variant) {
                        return err("queue move", e);
                    }
                    let dest_wide = wide(&dest_id);
                    if let Err(e) = self.content.Move(
                        &collection,
                        PCWSTR(dest_wide.as_ptr()),
                        std::ptr::null_mut(),
                    ) {
                        return err("move object (device may not support MTP move)", e);
                    }
                }
            }
            unsafe {
                let values = self.new_values()?;
                let name_wide = wide(&new_name);
                let _ = values.SetStringValue(&WPD_OBJECT_NAME, PCWSTR(name_wide.as_ptr()));
                let _ = values
                    .SetStringValue(&WPD_OBJECT_ORIGINAL_FILE_NAME, PCWSTR(name_wide.as_ptr()));
                let id_wide = wide(&object_id);
                match self
                    .properties()?
                    .SetValues(PCWSTR(id_wide.as_ptr()), &values)
                {
                    Ok(_) => {
                        self.cache.clear();
                        Ok(())
                    }
                    Err(e) => err("rename object (device may not support MTP rename)", e),
                }
            }
        }

        /// Free bytes of the storage volume containing `path`, if the
        /// device reports it. Used for the per-file space check that
        /// replaces Explorer's whole-batch pre-check.
        fn free_space_for(&mut self, path: &str) -> Option<u64> {
            let storage = normalize(path)
                .trim_matches('/')
                .split('/')
                .next()
                .map(|s| format!("/{s}"))?;
            let storage_id = self.resolve(&storage).ok()?;
            unsafe {
                let keys: IPortableDeviceKeyCollection =
                    CoCreateInstance(&PortableDeviceKeyCollection, None, CLSCTX_INPROC_SERVER)
                        .ok()?;
                let _ = keys.Add(&WPD_STORAGE_FREE_SPACE_IN_BYTES);
                let id_wide = wide(&storage_id);
                let values = self
                    .properties()
                    .ok()?
                    .GetValues(PCWSTR(id_wide.as_ptr()), &keys)
                    .ok()?;
                values
                    .GetUnsignedLargeIntegerValue(&WPD_STORAGE_FREE_SPACE_IN_BYTES)
                    .ok()
            }
        }

        fn download(
            &mut self,
            path: &str,
            local: &Path,
            progress: &ProgressTx,
            ack: &AckRx,
        ) -> CoreResult<()> {
            let object_id = self.resolve(path)?;
            let total = self.object_props(&object_id).map(|p| p.size).ok();
            if let Some(parent) = local.parent() {
                if !parent.as_os_str().is_empty() {
                    std::fs::create_dir_all(parent)?;
                }
            }
            unsafe {
                let resources = match self.content.Transfer() {
                    Ok(r) => r,
                    Err(e) => return err("transfer interface", e),
                };
                let id_wide = wide(&object_id);
                let mut optimal: u32 = 0;
                let mut stream: Option<IStream> = None;
                // STGM_READ = 0.
                if let Err(e) = resources.GetStream(
                    PCWSTR(id_wide.as_ptr()),
                    &WPD_RESOURCE_DEFAULT,
                    0,
                    &mut optimal,
                    &mut stream,
                ) {
                    return err("open download stream", e);
                }
                let stream = stream.ok_or_else(|| CoreError("MTP download: no stream".into()))?;
                let chunk = (optimal as usize).clamp(64 * 1024, 1024 * 1024);
                let mut writer = std::fs::File::create(local)?;
                let mut buf = vec![0u8; chunk];
                let mut done: u64 = 0;
                if !report(progress, ack, 0, total) {
                    return Err(CoreError("cancelled".into()));
                }
                loop {
                    let mut read: u32 = 0;
                    let hr = stream.Read(
                        buf.as_mut_ptr() as *mut _,
                        buf.len() as u32,
                        Some(&mut read),
                    );
                    if hr.is_err() {
                        return Err(CoreError(format!("MTP download read: {hr}")));
                    }
                    if read == 0 {
                        break;
                    }
                    writer.write_all(&buf[..read as usize])?;
                    done += read as u64;
                    if !report(progress, ack, done, total) {
                        return Err(CoreError("cancelled".into()));
                    }
                }
                Ok(())
            }
        }

        fn upload(
            &mut self,
            local: &Path,
            path: &str,
            progress: &ProgressTx,
            ack: &AckRx,
        ) -> CoreResult<()> {
            let size = std::fs::metadata(local)?.len();
            // Per-file space check (not Explorer's whole-batch one):
            // a queue of files that fit in total proceeds file by file.
            if let Some(free) = self.free_space_for(path) {
                if size > free {
                    return Err(CoreError(format!(
                        "MTP: file is {size} bytes but only {free} bytes free on device"
                    )));
                }
            }
            let (parent, name) = parent_and_name(path);
            let parent_id = self.resolve(&parent)?;
            // Overwrite semantics match AdbBackend::upload (push).
            if let Ok(existing) = self.resolve(path) {
                let _ = self.delete_object(&existing);
                self.cache.remove(&normalize(path));
            }
            unsafe {
                let values = self.new_values()?;
                let parent_wide = wide(&parent_id);
                let name_wide = wide(&name);
                let _ = values.SetStringValue(&WPD_OBJECT_PARENT_ID, PCWSTR(parent_wide.as_ptr()));
                let _ = values.SetStringValue(&WPD_OBJECT_NAME, PCWSTR(name_wide.as_ptr()));
                let _ = values
                    .SetStringValue(&WPD_OBJECT_ORIGINAL_FILE_NAME, PCWSTR(name_wide.as_ptr()));
                let _ = values.SetUnsignedLargeIntegerValue(&WPD_OBJECT_SIZE, size);
                let _ =
                    values.SetGuidValue(&WPD_OBJECT_CONTENT_TYPE, &WPD_CONTENT_TYPE_GENERIC_FILE);
                let _ = values.SetGuidValue(&WPD_OBJECT_FORMAT, &WPD_OBJECT_FORMAT_UNSPECIFIED);
                let mut stream: Option<IStream> = None;
                let mut optimal: u32 = 0;
                let mut cookie = PWSTR::null();
                if let Err(e) = self.content.CreateObjectWithPropertiesAndData(
                    &values,
                    &mut stream,
                    &mut optimal,
                    &mut cookie,
                ) {
                    return err(
                        "create upload object (name/format may be rejected by device)",
                        e,
                    );
                }
                let _ = take_pwstr(cookie);
                let stream = stream.ok_or_else(|| CoreError("MTP upload: no stream".into()))?;
                let chunk = (optimal as usize).clamp(64 * 1024, 1024 * 1024);
                let mut reader = std::fs::File::open(local)?;
                let mut buf = vec![0u8; chunk];
                let mut done: u64 = 0;
                if !report(progress, ack, 0, Some(size)) {
                    cancel_stream(&stream);
                    return Err(CoreError("cancelled".into()));
                }
                loop {
                    let n = reader.read(&mut buf)?;
                    if n == 0 {
                        break;
                    }
                    let mut written: u32 = 0;
                    let hr = stream.Write(buf.as_ptr() as *const _, n as u32, Some(&mut written));
                    if hr.is_err() || written as usize != n {
                        cancel_stream(&stream);
                        return Err(CoreError(format!("MTP upload write: {hr}")));
                    }
                    done += n as u64;
                    if !report(progress, ack, done, Some(size)) {
                        cancel_stream(&stream);
                        return Err(CoreError("cancelled".into()));
                    }
                }
                if let Err(e) = stream.Commit(STGC(0)) {
                    return err("commit upload", e);
                }
                self.cache.clear();
                Ok(())
            }
        }
    }

    /// PROPVARIANT borrowing a wide string; WPD copies it on Add, so
    /// the buffer only has to outlive that call. ManuallyDrop is
    /// load-bearing: PROPVARIANT's Drop calls PropVariantClear, which
    /// would CoTaskMemFree the borrowed Rust buffer and corrupt the
    /// host process heap (this crashed Total Commander on MTP delete).
    fn lpwstr_variant(wide: &[u16]) -> std::mem::ManuallyDrop<PROPVARIANT> {
        let mut variant = PROPVARIANT::default();
        unsafe {
            (*variant.Anonymous.Anonymous).vt = VT_LPWSTR;
            (*variant.Anonymous.Anonymous).Anonymous.pwszVal = PWSTR(wide.as_ptr() as *mut u16);
        }
        std::mem::ManuallyDrop::new(variant)
    }

    fn parent_of(path: &str) -> String {
        match path.rfind('/') {
            Some(0) | None => String::new(),
            Some(i) => path[..i].to_string(),
        }
    }

    fn report(progress: &ProgressTx, ack: &AckRx, done: u64, total: Option<u64>) -> bool {
        if progress.send((done, total)).is_err() {
            return false;
        }
        ack.recv().unwrap_or(false)
    }

    unsafe fn cancel_stream(stream: &IStream) {
        // Best effort: tell the device the object is abandoned instead
        // of leaving a partial file behind.
        if let Ok(data) = stream.cast::<IPortableDeviceDataStream>() {
            let _ = data.Cancel();
        }
    }

    fn propvariant_date_to_unix(variant: &PROPVARIANT) -> Option<u64> {
        unsafe {
            let inner = &variant.Anonymous.Anonymous;
            // VT_DATE = 7: f64 days since 1899-12-30.
            if inner.vt.0 != 7 {
                return None;
            }
            let days = inner.Anonymous.date;
            let unix = (days - 25569.0) * 86400.0;
            if unix.is_finite() && unix > 0.0 {
                Some(unix as u64)
            } else {
                None
            }
        }
    }

    // Silence unused-import noise for keys only referenced in docs.
    #[allow(dead_code)]
    fn _keys(_: &PROPERTYKEY) {}

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn borrowed_lpwstr_variant_drop_does_not_free_buffer() {
            let buf = wide("object-id");
            let variant = lpwstr_variant(&buf);
            #[allow(undropped_manually_drops)]
            drop(variant);
            // Buffer must still be intact and owned by us.
            assert_eq!(buf, wide("object-id"));
        }
    }
}

pub use imp::list_mtp_devices;
