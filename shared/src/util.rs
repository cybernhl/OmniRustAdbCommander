pub fn thousands(n: u64) -> String {
    let s = n.to_string();
    let mut out = String::new();
    for (i, ch) in s.chars().enumerate() {
        if i > 0 && (s.len() - i).is_multiple_of(3) {
            out.push(',');
        }
        out.push(ch);
    }
    out
}

pub fn fmt_date(epoch: Option<u64>) -> String {
    let Some(secs) = epoch else {
        return String::new();
    };
    // Civil-from-days (Howard Hinnant algorithm), local offset not applied:
    // core timestamps are Unix seconds; display UTC+8 for the user's locale.
    let secs = secs + 8 * 3600;
    let days = (secs / 86400) as i64;
    let tod = secs % 86400;
    let z = days + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    format!(
        "{y:04}/{m:02}/{d:02} {:02}:{:02}",
        tod / 3600,
        (tod % 3600) / 60
    )
}

pub fn split_ext(name: &str, is_dir: bool) -> (String, String) {
    if is_dir {
        return (name.to_string(), String::new());
    }
    match name.rfind('.') {
        Some(i) if i > 0 => (name[..i].to_string(), name[i + 1..].to_string()),
        _ => (name.to_string(), String::new()),
    }
}

pub fn parent_path(path: &str) -> Option<String> {
    let trimmed = path.trim_end_matches(['/', '\\']);
    if trimmed.is_empty() || trimmed == "/" {
        return None;
    }
    // Windows drive root "C:" / "C:\"
    if trimmed.len() == 2 && trimmed.as_bytes()[1] == b':' {
        return None;
    }
    let idx = trimmed.rfind(['/', '\\'])?;
    if idx == 0 {
        return Some("/".to_string());
    }
    let parent = &trimmed[..idx];
    if parent.len() == 2 && parent.as_bytes()[1] == b':' {
        return Some(format!("{parent}\\"));
    }
    Some(parent.to_string())
}

pub fn base_name(path: &str) -> String {
    path.trim_end_matches(['/', '\\'])
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or(path)
        .to_string()
}

/// Free/total space for a local path (Windows GetDiskFreeSpaceExW,
/// Unix statvfs via libc-free fallback: None).
pub fn disk_space(path: &str) -> Option<(u64, u64)> {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        #[link(name = "kernel32")]
        extern "system" {
            fn GetDiskFreeSpaceExW(
                dir: *const u16,
                free_avail: *mut u64,
                total: *mut u64,
                total_free: *mut u64,
            ) -> i32;
        }
        let wide: Vec<u16> = std::ffi::OsStr::new(path)
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        let (mut free, mut total, mut tf) = (0u64, 0u64, 0u64);
        let ok = unsafe { GetDiskFreeSpaceExW(wide.as_ptr(), &mut free, &mut total, &mut tf) };
        if ok != 0 {
            return Some((free, total));
        }
        None
    }
    #[cfg(not(windows))]
    {
        let _ = path;
        None
    }
}

/// Windows volume label for a drive root like "C:\".
pub fn volume_label(root: &str) -> Option<String> {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        #[link(name = "kernel32")]
        extern "system" {
            fn GetVolumeInformationW(
                root: *const u16,
                name_buf: *mut u16,
                name_len: u32,
                serial: *mut u32,
                max_comp: *mut u32,
                flags: *mut u32,
                fs_buf: *mut u16,
                fs_len: u32,
            ) -> i32;
        }
        let wide: Vec<u16> = std::ffi::OsStr::new(root)
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        let mut buf = [0u16; 256];
        let ok = unsafe {
            GetVolumeInformationW(
                wide.as_ptr(),
                buf.as_mut_ptr(),
                buf.len() as u32,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                0,
            )
        };
        if ok != 0 {
            let len = buf.iter().position(|&c| c == 0).unwrap_or(0);
            let label = String::from_utf16_lossy(&buf[..len]);
            if !label.is_empty() {
                return Some(label);
            }
        }
        None
    }
    #[cfg(not(windows))]
    {
        let _ = root;
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn date_and_parent() {
        assert_eq!(fmt_date(Some(0)), "1970/01/01 08:00");
        assert_eq!(parent_path("/sdcard/DCIM").as_deref(), Some("/sdcard"));
        assert_eq!(parent_path("/sdcard").as_deref(), Some("/"));
        assert_eq!(parent_path("/"), None);
        assert_eq!(parent_path("C:\\").as_deref(), None);
        assert_eq!(parent_path("C:\\Users").as_deref(), Some("C:\\"));
        assert_eq!(thousands(1234567), "1,234,567");
    }
}
