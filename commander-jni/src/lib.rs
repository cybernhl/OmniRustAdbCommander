//! JNI bridge between the Compose desktop shell and commander-core.
//!
//! The boundary is deliberately boring: JSON strings in, JSON strings out,
//! mirroring the serde shapes of `Command` / `Event` / `Location` /
//! `TaskSnapshot`. Every reply is `{"ok": <payload>}` or
//! `{"error": "<message>"}`. No JNI object graphs to keep in sync when the
//! core model grows; Kotlin parses with kotlinx.serialization.
//!
//! Kotlin side: `idv.neo.commander.NativeCore`.

use commander_core::{local_roots, Command, DeviceInfo, Event, Location, Session};
use jni::objects::{JClass, JObject, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use std::sync::mpsc;
use std::time::Duration;

struct NativeSession {
    session: Session,
    events: mpsc::Receiver<Event>,
}

fn ok_json<T: serde::Serialize>(payload: T) -> String {
    serde_json::json!({ "ok": payload }).to_string()
}

/// The Compose shell does not speak MTP yet (docs/MTP-SPEC.md batch
/// plan); hide MTP devices from it instead of letting a WPD PnP id be
/// mistaken for an ADB serial.
fn adb_only(devices: Vec<DeviceInfo>) -> Vec<DeviceInfo> {
    devices
        .into_iter()
        .filter(|d| d.transport == "adb")
        .collect()
}

fn err_json(message: impl std::fmt::Display) -> String {
    serde_json::json!({ "error": message.to_string() }).to_string()
}

fn to_jstring(env: &mut JNIEnv, text: String) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn from_jstring(env: &mut JNIEnv, value: &JString) -> Result<String, String> {
    env.get_string(value)
        .map(|s| s.into())
        .map_err(|e| e.to_string())
}

/// # Safety
/// `handle` must come from `nativeCreate` and not be destroyed yet.
unsafe fn session_ref<'a>(handle: jlong) -> Option<&'a NativeSession> {
    if handle == 0 {
        None
    } else {
        Some(&*(handle as *const NativeSession))
    }
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeCreate(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let (session, events) = Session::new();
    Box::into_raw(Box::new(NativeSession { session, events })) as jlong
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        // SAFETY: handle was created by nativeCreate and is destroyed once.
        unsafe { drop(Box::from_raw(handle as *mut NativeSession)) };
    }
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeExecute(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    command_json: JString,
) -> jstring {
    let reply = (|| -> Result<String, String> {
        let native = unsafe { session_ref(handle) }.ok_or("invalid handle")?;
        let text = from_jstring(&mut env, &command_json)?;
        let command: Command =
            serde_json::from_str(&text).map_err(|e| format!("bad command json: {e}"))?;
        let ids = native.session.execute(command).map_err(|e| e.0)?;
        Ok(ok_json(ids))
    })()
    .unwrap_or_else(err_json);
    to_jstring(&mut env, reply)
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeListDir(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    location_json: JString,
) -> jstring {
    let reply = (|| -> Result<String, String> {
        let native = unsafe { session_ref(handle) }.ok_or("invalid handle")?;
        let text = from_jstring(&mut env, &location_json)?;
        let location: Location =
            serde_json::from_str(&text).map_err(|e| format!("bad location json: {e}"))?;
        let entries = native.session.list_dir(&location).map_err(|e| e.0)?;
        Ok(ok_json(entries))
    })()
    .unwrap_or_else(err_json);
    to_jstring(&mut env, reply)
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeDevices(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let reply = (|| -> Result<String, String> {
        let native = unsafe { session_ref(handle) }.ok_or("invalid handle")?;
        let devices = adb_only(native.session.devices().map_err(|e| e.0)?);
        Ok(ok_json(devices))
    })()
    .unwrap_or_else(err_json);
    to_jstring(&mut env, reply)
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeLocalRoots(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
) -> jstring {
    to_jstring(&mut env, ok_json(local_roots()))
}

#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativeTasks(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let reply = (|| -> Result<String, String> {
        let native = unsafe { session_ref(handle) }.ok_or("invalid handle")?;
        Ok(ok_json(native.session.tasks()))
    })()
    .unwrap_or_else(err_json);
    to_jstring(&mut env, reply)
}

/// Blocks up to `timeout_ms` waiting for one core event.
/// Returns null on timeout so the Kotlin poll loop can check shutdown.
#[no_mangle]
pub extern "system" fn Java_idv_neo_commander_NativeCore_nativePollEvent(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    timeout_ms: jlong,
) -> jstring {
    let native = match unsafe { session_ref(handle) } {
        Some(native) => native,
        None => return to_jstring(&mut env, err_json("invalid handle")),
    };
    let timeout = Duration::from_millis(timeout_ms.max(0) as u64);
    match native.events.recv_timeout(timeout) {
        Ok(Event::DevicesChanged(devices)) => {
            to_jstring(&mut env, ok_json(Event::DevicesChanged(adb_only(devices))))
        }
        Ok(event) => to_jstring(&mut env, ok_json(event)),
        Err(mpsc::RecvTimeoutError::Timeout) => std::ptr::null_mut(),
        Err(mpsc::RecvTimeoutError::Disconnected) => {
            to_jstring(&mut env, err_json("event channel closed"))
        }
    }
}

// Keep JObject referenced so the jni version's unused-import lint stays quiet
// across feature combinations.
#[allow(dead_code)]
fn _unused(_: JObject) {}
