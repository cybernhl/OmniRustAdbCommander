//! Rust UI shell (egui) for OmniRustAdbCommander.
//!
//! Lives in `shared/` next to the Compose UI (same folder convention:
//! `app/` = entry point, `shared/` = UI). Talks to commander-core only
//! through Command in / Event out / TaskSnapshot, identical boundary to
//! the Compose shell; no JNI, single small exe.

mod theme;
mod util;

use commander_core::{
    local_roots, Command, DeviceInfo, Endpoint, Event, FileEntry, Location, Session, TaskId,
    TaskKind, TaskSnapshot, TaskStatus,
};
use eframe::egui;
use std::collections::HashMap;
use std::sync::mpsc::Receiver;
use std::time::Instant;
use theme::{Colors, THEMES};
use util::{base_name, disk_space, fmt_date, parent_path, split_ext, thousands, volume_label};

fn install_cjk_font(ctx: &egui::Context) {
    // egui's bundled fonts have no CJK glyphs; load a system font so
    // Chinese UI text and file names render instead of tofu boxes.
    let candidates = [
        "C:\\Windows\\Fonts\\msjh.ttc",
        "C:\\Windows\\Fonts\\msyh.ttc",
        "C:\\Windows\\Fonts\\mingliu.ttc",
        "/System/Library/Fonts/PingFang.ttc",
        "/System/Library/Fonts/STHeiti Medium.ttc",
        "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
    ];
    for path in candidates {
        if let Ok(bytes) = std::fs::read(path) {
            let mut fonts = egui::FontDefinitions::default();
            fonts
                .font_data
                .insert("cjk".to_owned(), egui::FontData::from_owned(bytes));
            fonts
                .families
                .entry(egui::FontFamily::Proportional)
                .or_default()
                .insert(0, "cjk".to_owned());
            fonts
                .families
                .entry(egui::FontFamily::Monospace)
                .or_default()
                .push("cjk".to_owned());
            ctx.set_fonts(fonts);
            return;
        }
    }
}

#[derive(Clone)]
struct Pane {
    location: Location,
    entries: Vec<FileEntry>,
    /// Selected names in selection order (queue order = insertion order).
    selected: Vec<String>,
    anchor: Option<usize>,
    error: Option<String>,
}

impl Pane {
    fn new(location: Location) -> Self {
        Self {
            location,
            entries: Vec::new(),
            selected: Vec::new(),
            anchor: None,
            error: None,
        }
    }
    fn is_selected(&self, name: &str) -> bool {
        self.selected.iter().any(|n| n == name)
    }
    fn selected_entries(&self) -> Vec<FileEntry> {
        self.selected
            .iter()
            .filter_map(|n| self.entries.iter().find(|e| &e.name == n).cloned())
            .collect()
    }
}

#[derive(Clone, Copy, PartialEq)]
enum OverwritePolicy {
    Ask,
    ReplaceAll,
    SkipAll,
}

#[derive(Clone, Copy, PartialEq)]
enum Decision {
    Replace,
    ReplaceAll,
    Skip,
    SkipAll,
    Cancel,
    Rename,
    Append,
}

struct OverwritePrompt {
    src: Location,
    entry: FileEntry,
    dst_existing: FileEntry,
    can_append: bool,
}

struct PendingTransfer {
    from: usize,
    move_: bool,
    dst_dir: Location,
    policy: OverwritePolicy,
    /// (entry, dst_name override, append) approved so far.
    approved: Vec<(FileEntry, Option<String>, bool)>,
    queue: Vec<FileEntry>,
    prompt: Option<OverwritePrompt>,
    via_queue: bool,
}

enum Dialog {
    Transfer {
        from: usize,
        move_: bool,
        dst_text: String,
        mask: String,
        policy: OverwritePolicy,
        options_open: bool,
        adb_upload: bool,
    },
    Mkdir {
        pane: usize,
        name: String,
    },
    Rename {
        pane: usize,
        old: String,
        name: String,
    },
    Delete {
        pane: usize,
        names: Vec<String>,
        /// Non-empty dir prompts collected after confirm.
        nonempty: Vec<String>,
        delete_all: bool,
        stage: u8, // 0 confirm, 1 nonempty prompts, 2 running foreground
    },
    AbortConfirm {
        ids: Vec<TaskId>,
        label: String,
    },
}

struct Foreground {
    ids: Vec<TaskId>,
    title: String,
    backgrounded: bool,
}

pub struct CommanderApp {
    session: Session,
    events: Receiver<Event>,
    panes: [Pane; 2],
    active: usize,
    devices: Vec<DeviceInfo>,
    roots: Vec<String>,
    theme: usize,
    status: String,
    command_line: String,
    tasks: HashMap<TaskId, TaskSnapshot>,
    task_order: Vec<TaskId>,
    paused: bool,
    speed_limit_on: bool,
    speed_limit_kbps: String,
    btm_open: bool,
    btm_selected: Option<TaskId>,
    last_error: Option<String>,
    dialog: Option<Dialog>,
    pending: Option<PendingTransfer>,
    foreground: Option<Foreground>,
    /// (task id, transferred, instant) samples for speed display.
    speed_sample: Option<(TaskId, u64, Instant, f64)>,
    drag: Option<DragState>,
    exit: bool,
}

struct DragState {
    from: usize,
    names: Vec<String>,
    start: egui::Pos2,
    current: egui::Pos2,
    active: bool,
}

impl CommanderApp {
    pub fn new(cc: &eframe::CreationContext<'_>) -> Self {
        install_cjk_font(&cc.egui_ctx);
        let (session, events) = Session::new();
        let roots = local_roots();
        let left = roots.first().cloned().unwrap_or_else(|| "/".into());
        let right = roots.get(1).cloned().unwrap_or_else(|| left.clone());
        let mut app = Self {
            session,
            events,
            panes: [
                Pane::new(Location::local(left)),
                Pane::new(Location::local(right)),
            ],
            active: 0,
            devices: Vec::new(),
            roots,
            theme: 0,
            status: "就緒".into(),
            command_line: String::new(),
            tasks: HashMap::new(),
            task_order: Vec::new(),
            paused: false,
            speed_limit_on: false,
            speed_limit_kbps: "5.0".into(),
            btm_open: false,
            btm_selected: None,
            last_error: None,
            dialog: None,
            pending: None,
            foreground: None,
            speed_sample: None,
            drag: None,
            exit: false,
        };
        app.devices = app.session.devices().unwrap_or_default();
        app.reload(0);
        app.reload(1);
        app
    }

    fn colors(&self) -> Colors {
        THEMES[self.theme]
    }

    fn reload(&mut self, idx: usize) {
        let loc = self.panes[idx].location.clone();
        match self.session.list_dir(&loc) {
            Ok(mut entries) => {
                entries.sort_by(|a, b| {
                    b.is_dir
                        .cmp(&a.is_dir)
                        .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
                });
                self.panes[idx].entries = entries;
                self.panes[idx].error = None;
            }
            Err(e) => {
                self.panes[idx].entries.clear();
                self.panes[idx].error = Some(e.to_string());
            }
        }
        let names: Vec<String> = self.panes[idx]
            .entries
            .iter()
            .map(|e| e.name.clone())
            .collect();
        self.panes[idx].selected.retain(|n| names.contains(n));
    }

    fn navigate(&mut self, idx: usize, location: Location) {
        self.panes[idx].location = location;
        self.panes[idx].selected.clear();
        self.panes[idx].anchor = None;
        self.active = idx;
        self.reload(idx);
    }

    fn poll_events(&mut self, ctx: &egui::Context) {
        let mut dirty_panes = false;
        while let Ok(ev) = self.events.try_recv() {
            match ev {
                Event::DevicesChanged(devices) => {
                    self.devices = devices;
                }
                Event::TaskQueued(snap) => {
                    if !self.tasks.contains_key(&snap.id) {
                        self.task_order.push(snap.id);
                    }
                    self.tasks.insert(snap.id, snap);
                }
                Event::TaskStarted { id } => {
                    if let Some(t) = self.tasks.get_mut(&id) {
                        t.status = TaskStatus::Running;
                    }
                }
                Event::TaskProgress {
                    id,
                    transferred,
                    total,
                } => {
                    if let Some(t) = self.tasks.get_mut(&id) {
                        t.transferred = transferred;
                        t.total = total;
                    }
                }
                Event::TaskFinished { id } => {
                    // TC: finished tasks leave the queue list immediately.
                    self.tasks.remove(&id);
                    self.task_order.retain(|&x| x != id);
                    dirty_panes = true;
                }
                Event::TaskFailed { id, message } => {
                    self.tasks.remove(&id);
                    self.task_order.retain(|&x| x != id);
                    self.last_error = Some(format!("任務 {id} 失敗：{message}"));
                    self.status = format!("任務 {id} 失敗：{message}");
                    dirty_panes = true;
                }
                Event::TaskCancelled { id } => {
                    self.tasks.remove(&id);
                    self.task_order.retain(|&x| x != id);
                    self.status = format!("任務 {id} 已取消");
                    dirty_panes = true;
                }
                Event::QueuePaused => self.paused = true,
                Event::QueueResumed => self.paused = false,
            }
        }
        if dirty_panes {
            self.reload(0);
            self.reload(1);
        }
        if !self.tasks.is_empty() {
            ctx.request_repaint_after(std::time::Duration::from_millis(200));
        }
    }

    fn running_task(&self) -> Option<&TaskSnapshot> {
        self.task_order
            .iter()
            .filter_map(|id| self.tasks.get(id))
            .find(|t| t.status == TaskStatus::Running)
            .or_else(|| {
                self.task_order
                    .iter()
                    .filter_map(|id| self.tasks.get(id))
                    .next()
            })
    }

    fn speed_kbps(&mut self) -> f64 {
        if self.paused {
            return 0.0;
        }
        let Some(t) = self.running_task() else {
            return 0.0;
        };
        let (id, transferred) = (t.id, t.transferred);
        let now = Instant::now();
        match self.speed_sample {
            Some((sid, prev, at, speed)) if sid == id => {
                let dt = now.duration_since(at).as_secs_f64();
                if dt >= 0.5 {
                    let s = (transferred.saturating_sub(prev)) as f64 / 1024.0 / dt;
                    self.speed_sample = Some((id, transferred, now, s));
                    s
                } else {
                    speed
                }
            }
            _ => {
                self.speed_sample = Some((id, transferred, now, 0.0));
                0.0
            }
        }
    }
}

fn task_label(t: &TaskSnapshot) -> String {
    match &t.kind {
        TaskKind::Copy { src, dst } => {
            format!("copy:{} -> {}", src.path, dst.path)
        }
        TaskKind::Move { src, dst } => {
            format!("move:{} -> {}", src.path, dst.path)
        }
        TaskKind::Mkdir { dst } => format!("mkdir:{}", dst.path),
        TaskKind::Delete { target } => format!("delete:{}", target.path),
    }
}

fn task_title(t: &TaskSnapshot) -> String {
    match &t.kind {
        TaskKind::Copy { src, .. } | TaskKind::Move { src, .. } => base_name(&src.path),
        TaskKind::Mkdir { dst } => base_name(&dst.path),
        TaskKind::Delete { target } => base_name(&target.path),
    }
}

impl CommanderApp {
    /// Start a transfer: overwrite-check top-level names first (TC asks
    /// per existing file), then enqueue approved items in selection order.
    #[allow(clippy::too_many_arguments)]
    fn start_transfer(
        &mut self,
        from: usize,
        names: Vec<String>,
        move_: bool,
        dst_dir: Location,
        policy: OverwritePolicy,
        mask: &str,
        via_queue: bool,
    ) {
        let entries: Vec<FileEntry> = names
            .iter()
            .filter_map(|n| {
                self.panes[from]
                    .entries
                    .iter()
                    .find(|e| &e.name == n)
                    .cloned()
            })
            .filter(|e| e.is_dir || mask_matches(mask, &e.name))
            .collect();
        if entries.is_empty() {
            self.status = "沒有符合的項目".into();
            return;
        }
        self.pending = Some(PendingTransfer {
            from,
            move_,
            dst_dir,
            policy,
            approved: Vec::new(),
            queue: entries,
            prompt: None,
            via_queue,
        });
        self.advance_pending();
    }

    fn advance_pending(&mut self) {
        loop {
            let Some(p) = &mut self.pending else { return };
            if p.prompt.is_some() {
                return;
            }
            let Some(entry) = p.queue.first().cloned() else {
                let p = self.pending.take().unwrap();
                self.enqueue_approved(p);
                return;
            };
            p.queue.remove(0);
            // Existing destination with same name?
            let dst_loc = p.dst_dir.join(&entry.name);
            let existing = self
                .session
                .list_dir(&p.dst_dir)
                .ok()
                .and_then(|list| list.into_iter().find(|e| e.name == entry.name));
            match existing {
                None => p.approved.push((entry, None, false)),
                Some(ex) if entry.is_dir && ex.is_dir => {
                    // Folder into folder merges without asking (TC).
                    p.approved.push((entry, None, false))
                }
                Some(ex) => match p.policy {
                    OverwritePolicy::ReplaceAll => p.approved.push((entry, None, false)),
                    OverwritePolicy::SkipAll => {}
                    OverwritePolicy::Ask => {
                        let can_append = !entry.is_dir
                            && self.panes[p.from].location.endpoint == Endpoint::Local
                            && p.dst_dir.endpoint == Endpoint::Local;
                        p.prompt = Some(OverwritePrompt {
                            src: self.panes[p.from].location.join(&entry.name),
                            entry,
                            dst_existing: ex,
                            can_append,
                        });
                        let _ = dst_loc;
                        return;
                    }
                },
            }
        }
    }

    fn decide_overwrite(&mut self, decision: Decision, rename_to: Option<String>) {
        let Some(p) = &mut self.pending else { return };
        let Some(prompt) = p.prompt.take() else {
            return;
        };
        match decision {
            Decision::Replace => p.approved.push((prompt.entry, None, false)),
            Decision::ReplaceAll => {
                p.policy = OverwritePolicy::ReplaceAll;
                p.approved.push((prompt.entry, None, false));
            }
            Decision::Skip => {}
            Decision::SkipAll => p.policy = OverwritePolicy::SkipAll,
            Decision::Cancel => {
                self.pending = None;
                self.status = "已取消（整批未加入佇列）".into();
                return;
            }
            Decision::Rename => {
                let name = rename_to.unwrap_or_else(|| prompt.entry.name.clone());
                p.approved.push((prompt.entry, Some(name), false));
            }
            Decision::Append => p.approved.push((prompt.entry, None, true)),
        }
        self.advance_pending();
    }

    fn enqueue_approved(&mut self, p: PendingTransfer) {
        let src_dir = self.panes[p.from].location.clone();
        let mut ids: Vec<TaskId> = Vec::new();
        let mut appended = 0usize;
        for (entry, dst_name, append) in &p.approved {
            if *append {
                // Append is local-file to local-file only, executed
                // directly (same as Compose shell).
                let src = src_dir.join(&entry.name);
                let dst = p.dst_dir.join(&entry.name);
                match append_local(&src.path, &dst.path) {
                    Ok(()) => appended += 1,
                    Err(e) => self.last_error = Some(format!("附加失敗：{e}")),
                }
                continue;
            }
            let cmd = if p.move_ {
                Command::EnqueueMove {
                    src: src_dir.join(&entry.name),
                    dst_dir: p.dst_dir.clone(),
                    dst_name: dst_name.clone(),
                }
            } else {
                Command::EnqueueCopy {
                    src: src_dir.join(&entry.name),
                    dst_dir: p.dst_dir.clone(),
                    dst_name: dst_name.clone(),
                }
            };
            match self.session.execute(cmd) {
                Ok(new_ids) => ids.extend(new_ids),
                Err(e) => self.last_error = Some(e.to_string()),
            }
        }
        self.panes[p.from].selected.clear();
        if appended > 0 {
            self.reload(0);
            self.reload(1);
        }
        if ids.is_empty() {
            self.status = if appended > 0 {
                format!("已附加 {appended} 個檔案")
            } else {
                "沒有加入任何任務".into()
            };
            return;
        }
        if p.via_queue {
            self.btm_open = true;
            self.status = format!("已添加到傳輸佇列（{} 個任務）", ids.len());
        } else {
            self.foreground = Some(Foreground {
                ids,
                title: if p.dst_dir.endpoint != Endpoint::Local && !p.move_ {
                    "正在上傳".into()
                } else if p.move_ {
                    "正在移動".into()
                } else {
                    "正在複製".into()
                },
                backgrounded: false,
            });
        }
    }

    fn request_transfer_dialog(&mut self, from: usize, move_: bool) {
        if self.panes[from].selected.is_empty() {
            self.status = "先選取檔案".into();
            return;
        }
        let dst = self.panes[1 - from].location.clone();
        let adb_upload = dst.endpoint != Endpoint::Local && !move_;
        self.dialog = Some(Dialog::Transfer {
            from,
            move_,
            dst_text: dst.path.clone(),
            mask: String::new(),
            policy: OverwritePolicy::Ask,
            options_open: false,
            adb_upload,
        });
    }

    fn apply_speed_limit(&mut self) {
        let kbps = if self.speed_limit_on {
            self.speed_limit_kbps
                .trim()
                .parse::<f64>()
                .ok()
                .filter(|v| *v > 0.0)
                .map(|v| v as u64)
        } else {
            None
        };
        let _ = self.session.execute(Command::SetSpeedLimit { kbps });
    }

    fn toggle_pause(&mut self) {
        let cmd = if self.paused {
            Command::ResumeQueue
        } else {
            Command::PauseQueue
        };
        let _ = self.session.execute(cmd);
        self.paused = !self.paused;
    }
}

fn mask_matches(mask: &str, name: &str) -> bool {
    let mask = mask.trim();
    if mask.is_empty() || mask == "*.*" || mask == "*" {
        return true;
    }
    mask.split(';').any(|pat| {
        let pat = pat.trim().trim_start_matches('*');
        if let Some(ext) = pat.strip_prefix('.') {
            name.rsplit('.')
                .next()
                .is_some_and(|e| e.eq_ignore_ascii_case(ext))
        } else {
            name.to_lowercase().contains(&pat.to_lowercase())
        }
    })
}

fn append_local(src: &str, dst: &str) -> std::io::Result<()> {
    use std::io::{Read, Write};
    let mut reader = std::fs::File::open(src)?;
    let mut writer = std::fs::OpenOptions::new().append(true).open(dst)?;
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        writer.write_all(&buf[..n])?;
    }
    Ok(())
}

impl eframe::App for CommanderApp {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.poll_events(ctx);
        let c = self.colors();
        apply_theme(ctx, c);
        self.handle_keys(ctx);

        egui::TopBottomPanel::top("menu").show(ctx, |ui| {
            egui::menu::bar(ui, |ui| {
                for menu in [
                    "檔案(F)",
                    "選擇(M)",
                    "命令(C)",
                    "網路(N)",
                    "顯示(W)",
                    "配置(O)",
                    "開始(S)",
                ] {
                    ui.menu_button(menu, |ui| {
                        if ui.button("重新整理 (Ctrl+R)").clicked() {
                            self.reload(0);
                            self.reload(1);
                            ui.close_menu();
                        }
                        if ui.button("重新啟動 ADB server").clicked() {
                            self.restart_adb();
                            ui.close_menu();
                        }
                        if ui.button("結束 (Alt+F4)").clicked() {
                            self.exit = true;
                            ui.close_menu();
                        }
                    });
                }
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    egui::ComboBox::from_id_salt("theme")
                        .selected_text(THEMES[self.theme].name)
                        .show_ui(ui, |ui| {
                            for (i, t) in THEMES.iter().enumerate() {
                                ui.selectable_value(&mut self.theme, i, t.name);
                            }
                        });
                    ui.label("主題");
                });
            });
            ui.horizontal(|ui| {
                if ui.button("⟳").on_hover_text("重新整理").clicked() {
                    self.reload(0);
                    self.reload(1);
                }
                if ui.button("↑").on_hover_text("上一層").clicked() {
                    self.go_parent(self.active);
                }
                if ui.button("＋").on_hover_text("新資料夾 (F7)").clicked() {
                    self.dialog = Some(Dialog::Mkdir {
                        pane: self.active,
                        name: String::new(),
                    });
                }
                if ui.button("✕").on_hover_text("刪除 (F8)").clicked() {
                    self.request_delete(self.active);
                }
                if ui.button("⇄").on_hover_text("交換窗格").clicked() {
                    self.panes.swap(0, 1);
                    self.active = 1 - self.active;
                }
                if ui.button("佇列").on_hover_text("背景傳輸管理員").clicked() {
                    self.btm_open = !self.btm_open;
                }
                if ui.button("重啟 ADB").clicked() {
                    self.restart_adb();
                }
            });
        });

        egui::TopBottomPanel::bottom("bottom").show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.label(">");
                let resp = ui.add(
                    egui::TextEdit::singleline(&mut self.command_line)
                        .desired_width(ui.available_width() - 220.0),
                );
                if resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)) {
                    self.run_command_line();
                }
                if !self.btm_open
                    && !self.tasks.is_empty()
                    && ui
                        .button(format!("顯示傳輸佇列 ({})", self.tasks.len()))
                        .clicked()
                {
                    self.btm_open = true;
                }
            });
            ui.horizontal(|ui| {
                let keys: [(&str, u8); 6] = [
                    ("F3 查看", 3),
                    ("F4 編輯", 4),
                    ("F5 複製", 5),
                    ("F6 移動", 6),
                    ("F7 新建", 7),
                    ("F8 刪除", 8),
                ];
                for (label, n) in keys {
                    if ui.button(label).clicked() {
                        self.fkey(n);
                    }
                }
                if ui.button("Alt+F4 退出").clicked() {
                    self.exit = true;
                }
                ui.label(&self.status);
            });
        });

        egui::CentralPanel::default().show(ctx, |ui| {
            // Explicit rect split: each pane gets an exact half of the
            // central area as its own top-down child Ui. (The previous
            // allocate_ui inside ui.horizontal inherited the horizontal
            // layout, so pane children were laid out left-to-right in
            // one squeezed line in the middle of the window.)
            let avail = ui.available_rect_before_wrap();
            let (left, right) = split_pane_rects(avail);
            for (idx, rect) in [(0, left), (1, right)] {
                let mut child = ui.new_child(
                    egui::UiBuilder::new()
                        .max_rect(rect)
                        .layout(egui::Layout::top_down(egui::Align::Min)),
                );
                child.set_clip_rect(rect);
                self.pane_ui(&mut child, idx);
            }
            ui.painter().line_segment(
                [
                    egui::pos2(avail.center().x, avail.top()),
                    egui::pos2(avail.center().x, avail.bottom()),
                ],
                egui::Stroke::new(1.0_f32, c.line),
            );
            ui.allocate_exact_size(avail.size(), egui::Sense::hover());
        });

        self.dialogs_ui(ctx);
        self.btm_ui(ctx);
        self.foreground_ui(ctx);
        self.drag_ghost(ctx);
        if self.exit {
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
        }
    }
}

/// Split the central area into two equal pane rects with a 1px gap.
fn split_pane_rects(avail: egui::Rect) -> (egui::Rect, egui::Rect) {
    let mid = avail.center().x;
    let left = egui::Rect::from_min_max(avail.min, egui::pos2(mid - 0.5, avail.bottom()));
    let right = egui::Rect::from_min_max(egui::pos2(mid + 0.5, avail.top()), avail.max);
    (left, right)
}

fn apply_theme(ctx: &egui::Context, c: Colors) {
    let mut v = egui::Visuals::light();
    v.panel_fill = c.bg;
    v.window_fill = c.bg;
    v.extreme_bg_color = c.pane;
    v.faint_bg_color = c.header;
    v.override_text_color = Some(c.ink);
    v.widgets.noninteractive.bg_fill = c.bg;
    v.widgets.noninteractive.fg_stroke.color = c.ink;
    v.widgets.inactive.bg_fill = c.button;
    v.widgets.inactive.fg_stroke.color = c.ink;
    v.widgets.hovered.bg_fill = c.selection;
    v.widgets.hovered.fg_stroke.color = c.on_selection;
    v.widgets.active.bg_fill = c.accent;
    v.widgets.active.fg_stroke.color = c.on_accent;
    v.selection.bg_fill = c.selection;
    v.selection.stroke.color = c.on_selection;
    v.hyperlink_color = c.accent;
    ctx.set_visuals(v);
    let mut style = (*ctx.style()).clone();
    style.spacing.item_spacing = egui::vec2(4.0, 2.0);
    style.spacing.button_padding = egui::vec2(6.0, 2.0);
    for (text_style, size) in [
        (egui::TextStyle::Body, 13.0),
        (egui::TextStyle::Button, 13.0),
        (egui::TextStyle::Small, 11.0),
    ] {
        style
            .text_styles
            .insert(text_style, egui::FontId::proportional(size));
    }
    ctx.set_style(style);
}

impl CommanderApp {
    fn restart_adb(&mut self) {
        match self.session.execute(Command::RestartAdbServer) {
            Ok(_) => self.status = "ADB server 已重新啟動".into(),
            Err(e) => self.status = format!("重啟 ADB 失敗：{e}"),
        }
        self.devices = self.session.devices().unwrap_or_default();
    }

    fn go_parent(&mut self, idx: usize) {
        if let Some(parent) = parent_path(&self.panes[idx].location.path) {
            let loc = Location {
                endpoint: self.panes[idx].location.endpoint.clone(),
                path: parent,
            };
            self.navigate(idx, loc);
        }
    }

    fn run_command_line(&mut self) {
        let text = self.command_line.trim().to_string();
        if text.is_empty() {
            return;
        }
        let idx = self.active;
        let endpoint = self.panes[idx].location.endpoint.clone();
        self.navigate(
            idx,
            Location {
                endpoint,
                path: text,
            },
        );
        self.command_line.clear();
    }

    fn fkey(&mut self, n: u8) {
        match n {
            3 | 4 => self.status = format!("F{n} 尚未實作"),
            5 => self.request_transfer_dialog(self.active, false),
            6 => self.request_transfer_dialog(self.active, true),
            7 => {
                self.dialog = Some(Dialog::Mkdir {
                    pane: self.active,
                    name: String::new(),
                })
            }
            8 => self.request_delete(self.active),
            _ => {}
        }
    }

    fn request_delete(&mut self, pane: usize) {
        let names = self.panes[pane].selected.clone();
        if names.is_empty() {
            self.status = "先選取要刪除的項目".into();
            return;
        }
        self.dialog = Some(Dialog::Delete {
            pane,
            names,
            nonempty: Vec::new(),
            delete_all: false,
            stage: 0,
        });
    }

    fn handle_keys(&mut self, ctx: &egui::Context) {
        if self.dialog.is_some() || self.pending.as_ref().is_some_and(|p| p.prompt.is_some()) {
            return;
        }
        let (ctrl, alt, shift) =
            ctx.input(|i| (i.modifiers.ctrl, i.modifiers.alt, i.modifiers.shift));
        let _ = shift;
        ctx.input(|i| {
            if alt && i.key_pressed(egui::Key::F4) {
                self.exit = true;
            }
            if ctrl && i.key_pressed(egui::Key::R) {
                self.reload(0);
                self.reload(1);
            }
            if ctrl && i.key_pressed(egui::Key::A) {
                let idx = self.active;
                self.panes[idx].selected = self.panes[idx]
                    .entries
                    .iter()
                    .map(|e| e.name.clone())
                    .collect();
            }
            if i.key_pressed(egui::Key::Tab) {
                self.active = 1 - self.active;
            }
            for (key, n) in [
                (egui::Key::F3, 3),
                (egui::Key::F4, 4),
                (egui::Key::F5, 5),
                (egui::Key::F6, 6),
                (egui::Key::F7, 7),
                (egui::Key::F8, 8),
            ] {
                if i.key_pressed(key) && !ctrl && !alt {
                    // handled below outside input borrow
                    let _ = n;
                }
            }
        });
        for (key, n) in [
            (egui::Key::F3, 3u8),
            (egui::Key::F4, 4),
            (egui::Key::F5, 5),
            (egui::Key::F6, 6),
            (egui::Key::F7, 7),
            (egui::Key::F8, 8),
        ] {
            if ctx.input(|i| i.key_pressed(key) && !i.modifiers.ctrl && !i.modifiers.alt) {
                self.fkey(n);
            }
        }
    }
}

impl CommanderApp {
    fn drive_label(&self, idx: usize) -> String {
        match &self.panes[idx].location.endpoint {
            Endpoint::Adb { serial } => format!("{serial} (ADB)"),
            Endpoint::Mtp { device_id } => self
                .devices
                .iter()
                .find(|d| &d.serial == device_id && d.transport == "mtp")
                .map(|d| d.label())
                .unwrap_or_else(|| "MTP 裝置".to_string()),
            Endpoint::Local => {
                let path = &self.panes[idx].location.path;
                self.roots
                    .iter()
                    .find(|r| path.starts_with(r.as_str()))
                    .map(|r| {
                        let letter = r.trim_end_matches(['\\', '/']).to_lowercase();
                        match volume_label(r) {
                            Some(label) => format!("{letter} [{label}]"),
                            None => letter,
                        }
                    })
                    .unwrap_or_else(|| path.clone())
            }
        }
    }

    fn pane_ui(&mut self, ui: &mut egui::Ui, idx: usize) {
        let c = self.colors();
        // Drive bar: dropdown + free space + reload at right.
        ui.horizontal(|ui| {
            let label = self.drive_label(idx);
            egui::ComboBox::from_id_salt(format!("drive{idx}"))
                .selected_text(label)
                .width(150.0)
                .show_ui(ui, |ui| {
                    for root in self.roots.clone() {
                        let text = match volume_label(&root) {
                            Some(l) => {
                                format!(
                                    "{} {}",
                                    root.trim_end_matches(['\\', '/']).to_lowercase(),
                                    l
                                )
                            }
                            None => root.clone(),
                        };
                        if ui.selectable_label(false, text).clicked() {
                            self.navigate(idx, Location::local(root));
                        }
                    }
                    // ADB entries come first (preferred transport);
                    // the same phone may also appear as MTP.
                    for dev in self.devices.clone() {
                        let text = dev.label();
                        if ui.selectable_label(false, text).clicked() {
                            let loc = dev.root_location();
                            self.navigate(idx, loc);
                        }
                    }
                    if ui.selectable_label(false, "\\ 網路芳鄰").clicked() {
                        match self.devices.first() {
                            Some(dev) => {
                                let loc = dev.root_location();
                                self.navigate(idx, loc);
                            }
                            None => {
                                self.status =
                                    "網路芳鄰：未偵測到裝置（插上 USB，ADB 授權或 MTP 檔案傳輸）"
                                        .into()
                            }
                        }
                    }
                });
            if self.panes[idx].location.endpoint == Endpoint::Local {
                if let Some((free, total)) = disk_space(&self.panes[idx].location.path) {
                    ui.label(
                        egui::RichText::new(format!(
                            "{} k of {} k free",
                            thousands(free / 1024),
                            thousands(total / 1024)
                        ))
                        .small()
                        .color(c.muted),
                    );
                }
            } else {
                let label = self.drive_label(idx);
                ui.label(egui::RichText::new(label).small().color(c.muted));
            }
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                if ui.button("⟳").on_hover_text("重新整理此窗格").clicked() {
                    self.active = idx;
                    self.reload(idx);
                    let _ = self.session.execute(Command::RefreshDevices);
                }
            });
        });
        // Path bar.
        let path_text = match &self.panes[idx].location.endpoint {
            Endpoint::Local => format!(
                "{}\\*.*",
                self.panes[idx].location.path.trim_end_matches('\\')
            ),
            Endpoint::Adb { serial } => {
                format!(
                    "\\\\{serial}{}\\*.*",
                    self.panes[idx].location.path.replace('/', "\\")
                )
            }
            Endpoint::Mtp { .. } => {
                format!(
                    "\\\\{}{}\\*.*",
                    self.drive_label(idx),
                    self.panes[idx].location.path.replace('/', "\\")
                )
            }
        };
        let (rect, _) =
            ui.allocate_exact_size(egui::vec2(ui.available_width(), 18.0), egui::Sense::hover());
        let fill = if self.active == idx {
            c.accent
        } else {
            c.header
        };
        let fg = if self.active == idx {
            c.on_accent
        } else {
            c.ink
        };
        ui.painter().rect_filled(rect, 0.0, fill);
        ui.painter().text(
            rect.left_center() + egui::vec2(4.0, 0.0),
            egui::Align2::LEFT_CENTER,
            path_text,
            egui::FontId::proportional(12.0),
            fg,
        );
        // Column header.
        self.column_row(ui, idx, None);
        // Entries.
        let height = (ui.available_height() - 22.0).max(60.0);
        egui::ScrollArea::vertical()
            .id_salt(format!("pane{idx}"))
            .max_height(height)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                if let Some(err) = self.panes[idx].error.clone() {
                    ui.colored_label(egui::Color32::RED, err);
                }
                if parent_path(&self.panes[idx].location.path).is_some() {
                    let resp = self.column_row(
                        ui,
                        idx,
                        Some((
                            "[..]".into(),
                            String::new(),
                            "<DIR>".into(),
                            String::new(),
                            String::new(),
                            false,
                        )),
                    );
                    if resp.double_clicked() {
                        self.go_parent(idx);
                    }
                }
                let entries = self.panes[idx].entries.clone();
                for (i, entry) in entries.iter().enumerate() {
                    let (name, ext) = split_ext(&entry.name, entry.is_dir);
                    let display = if entry.is_dir {
                        format!("[{name}]")
                    } else {
                        name
                    };
                    let size = if entry.is_dir {
                        "<DIR>".to_string()
                    } else {
                        thousands(entry.size)
                    };
                    let attr = if self.panes[idx].location.endpoint == Endpoint::Local {
                        let mut a = String::new();
                        if entry.is_dir {
                            a.push('d');
                        }
                        if entry.is_hidden {
                            a.push('h');
                        }
                        if a.is_empty() {
                            "---".into()
                        } else {
                            a
                        }
                    } else {
                        "---".into()
                    };
                    let selected = self.panes[idx].is_selected(&entry.name);
                    let resp = self.column_row(
                        ui,
                        idx,
                        Some((display, ext, size, fmt_date(entry.modified), attr, selected)),
                    );
                    if resp.clicked() {
                        self.active = idx;
                        let (ctrl, shift) =
                            ui.input(|inp| (inp.modifiers.ctrl, inp.modifiers.shift));
                        self.click_select(idx, i, ctrl, shift);
                    }
                    if resp.double_clicked() && entry.is_dir {
                        let loc = self.panes[idx].location.join(&entry.name);
                        self.navigate(idx, loc);
                    }
                    if resp.drag_started() {
                        if !self.panes[idx].is_selected(&entry.name) {
                            self.panes[idx].selected = vec![entry.name.clone()];
                            self.panes[idx].anchor = Some(i);
                        }
                        self.active = idx;
                        let pos = ui
                            .input(|inp| inp.pointer.interact_pos())
                            .unwrap_or_default();
                        self.drag = Some(DragState {
                            from: idx,
                            names: self.panes[idx].selected.clone(),
                            start: pos,
                            current: pos,
                            active: false,
                        });
                    }
                    let entry_name = entry.name.clone();
                    resp.context_menu(|ui| {
                        self.context_menu(ui, idx, &entry_name);
                    });
                }
                // Blank area context menu.
                let blank = ui.allocate_response(
                    egui::vec2(ui.available_width(), 40.0),
                    egui::Sense::click(),
                );
                blank.context_menu(|ui| {
                    if ui.button("新資料夾 (F7)").clicked() {
                        self.dialog = Some(Dialog::Mkdir {
                            pane: idx,
                            name: String::new(),
                        });
                        ui.close_menu();
                    }
                    if ui.button("重新整理 (Ctrl+R)").clicked() {
                        self.reload(idx);
                        ui.close_menu();
                    }
                });
            });
        // Pane status line.
        let pane = &self.panes[idx];
        let sel = pane.selected_entries();
        let sel_bytes: u64 = sel.iter().filter(|e| !e.is_dir).map(|e| e.size).sum();
        let total_bytes: u64 = pane
            .entries
            .iter()
            .filter(|e| !e.is_dir)
            .map(|e| e.size)
            .sum();
        let files = pane.entries.iter().filter(|e| !e.is_dir).count();
        let dirs = pane.entries.iter().filter(|e| e.is_dir).count();
        ui.label(
            egui::RichText::new(format!(
                "選定 {} k (共 {} k), {} 個檔案 (共 {} 個), {} 個資料夾 (共 {} 個)",
                thousands(sel_bytes / 1024),
                thousands(total_bytes / 1024),
                sel.iter().filter(|e| !e.is_dir).count(),
                files,
                sel.iter().filter(|e| e.is_dir).count(),
                dirs
            ))
            .small()
            .color(c.muted),
        );
        // Drop target: pointer released over this pane while dragging.
        if let Some(drag) = &self.drag {
            if drag.active && drag.from != idx {
                let rect = ui.max_rect();
                if ui.input(|i| i.pointer.any_released())
                    && ui
                        .input(|i| i.pointer.interact_pos())
                        .is_some_and(|p| rect.contains(p))
                {
                    let (from, names) = (drag.from, drag.names.clone());
                    let move_ = ui.input(|i| i.modifiers.shift);
                    let dst = self.panes[idx].location.clone();
                    self.drag = None;
                    self.start_transfer(from, names, move_, dst, OverwritePolicy::Ask, "", false);
                }
            }
        }
    }

    /// One 5-column row; None = header. Returns response for entry rows.
    fn column_row(
        &mut self,
        ui: &mut egui::Ui,
        _idx: usize,
        row: Option<(String, String, String, String, String, bool)>,
    ) -> egui::Response {
        let c = self.colors();
        let width = ui.available_width();
        let (rect, resp) =
            ui.allocate_exact_size(egui::vec2(width, 17.0), egui::Sense::click_and_drag());
        let is_header = row.is_none();
        let (name, ext, size, date, attr, selected) = row.unwrap_or_else(|| {
            (
                "檔案名".into(),
                "副檔名".into(),
                "大小".into(),
                "日期時間".into(),
                "屬性".into(),
                false,
            )
        });
        let painter = ui.painter();
        if is_header {
            painter.rect_filled(rect, 0.0, c.header);
        } else if selected {
            painter.rect_filled(rect, 0.0, c.selection);
        }
        let fg = if selected && !is_header {
            c.on_selection
        } else {
            c.ink
        };
        let font = egui::FontId::proportional(12.0);
        // Fixed columns from the right: Attr 48, Date 126, Size 108, Ext 56,
        // each separated by a divider; Name takes the rest.
        let attr_x = rect.right() - 48.0;
        let date_x = attr_x - 9.0 - 126.0;
        let size_r = date_x - 9.0;
        let ext_x = size_r - 108.0 - 9.0;
        let name_r = ext_x - 9.0;
        let clip = |x0: f32, x1: f32| {
            egui::Rect::from_min_max(egui::pos2(x0, rect.top()), egui::pos2(x1, rect.bottom()))
        };
        painter.with_clip_rect(clip(rect.left(), name_r)).text(
            egui::pos2(rect.left() + 3.0, rect.center().y),
            egui::Align2::LEFT_CENTER,
            name,
            font.clone(),
            fg,
        );
        painter
            .with_clip_rect(clip(ext_x, size_r - 108.0 + 56.0))
            .text(
                egui::pos2(ext_x, rect.center().y),
                egui::Align2::LEFT_CENTER,
                ext,
                font.clone(),
                fg,
            );
        painter.text(
            egui::pos2(size_r, rect.center().y),
            egui::Align2::RIGHT_CENTER,
            size,
            font.clone(),
            fg,
        );
        painter.text(
            egui::pos2(date_x, rect.center().y),
            egui::Align2::LEFT_CENTER,
            date,
            font.clone(),
            fg,
        );
        painter.text(
            egui::pos2(attr_x, rect.center().y),
            egui::Align2::LEFT_CENTER,
            attr,
            font,
            fg,
        );
        for x in [name_r + 4.0, ext_x + 56.0 + 4.0, size_r + 4.0, attr_x - 5.0] {
            painter.line_segment(
                [egui::pos2(x, rect.top()), egui::pos2(x, rect.bottom())],
                egui::Stroke::new(1.0_f32, c.line),
            );
        }
        resp
    }

    fn click_select(&mut self, idx: usize, i: usize, ctrl: bool, shift: bool) {
        let entry_name = self.panes[idx].entries[i].name.clone();
        if shift {
            if let Some(anchor) = self.panes[idx].anchor {
                let (lo, hi) = (anchor.min(i), anchor.max(i));
                self.panes[idx].selected = self.panes[idx].entries[lo..=hi]
                    .iter()
                    .map(|e| e.name.clone())
                    .collect();
                return;
            }
        }
        if ctrl {
            if let Some(pos) = self.panes[idx]
                .selected
                .iter()
                .position(|n| n == &entry_name)
            {
                self.panes[idx].selected.remove(pos);
            } else {
                self.panes[idx].selected.push(entry_name);
            }
            self.panes[idx].anchor = Some(i);
        } else {
            self.panes[idx].selected = vec![entry_name];
            self.panes[idx].anchor = Some(i);
        }
    }

    fn context_menu(&mut self, ui: &mut egui::Ui, idx: usize, entry_name: &str) {
        if !self.panes[idx].is_selected(entry_name) {
            self.panes[idx].selected = vec![entry_name.to_string()];
        }
        self.active = idx;
        let names = self.panes[idx].selected.clone();
        let count = names.len();
        if ui.button("複製到另一窗格 (F5)").clicked() {
            ui.close_menu();
            self.request_transfer_dialog(idx, false);
        }
        if ui.button("移動到另一窗格 (F6)").clicked() {
            ui.close_menu();
            self.request_transfer_dialog(idx, true);
        }
        if ui.button("添加到傳輸佇列（複製）").clicked() {
            ui.close_menu();
            let dst = self.panes[1 - idx].location.clone();
            self.start_transfer(
                idx,
                names.clone(),
                false,
                dst,
                OverwritePolicy::Ask,
                "",
                true,
            );
            self.status = "已添加到傳輸佇列（排在現有任務之後依序傳）".into();
        }
        if ui.button("添加到傳輸佇列（移動）").clicked() {
            ui.close_menu();
            let dst = self.panes[1 - idx].location.clone();
            self.start_transfer(
                idx,
                names.clone(),
                true,
                dst,
                OverwritePolicy::Ask,
                "",
                true,
            );
            self.status = "已添加到傳輸佇列（排在現有任務之後依序傳）".into();
        }
        ui.separator();
        if ui.button("重新命名").clicked() {
            ui.close_menu();
            if count == 1 {
                self.dialog = Some(Dialog::Rename {
                    pane: idx,
                    old: names[0].clone(),
                    name: names[0].clone(),
                });
            } else {
                self.status = "重新命名一次只能選一個".into();
            }
        }
        if ui.button("新資料夾 (F7)").clicked() {
            ui.close_menu();
            self.dialog = Some(Dialog::Mkdir {
                pane: idx,
                name: String::new(),
            });
        }
        if ui.button(format!("刪除 {count} 個項目 (F8)")).clicked() {
            ui.close_menu();
            self.request_delete(idx);
        }
    }

    fn drag_ghost(&mut self, ctx: &egui::Context) {
        let Some(drag) = &mut self.drag else { return };
        if let Some(pos) = ctx.input(|i| i.pointer.interact_pos()) {
            drag.current = pos;
            if drag.start.distance(pos) > 6.0 {
                drag.active = true;
            }
        }
        if ctx.input(|i| i.pointer.any_released()) && !drag.active {
            self.drag = None;
            return;
        }
        if drag.active {
            let c = THEMES[self.theme];
            let text = format!("{} 個項目", drag.names.len());
            let pos = drag.current + egui::vec2(12.0, 12.0);
            let painter = ctx.layer_painter(egui::LayerId::new(
                egui::Order::Tooltip,
                egui::Id::new("drag-ghost"),
            ));
            let rect = egui::Rect::from_min_size(pos, egui::vec2(110.0, 20.0));
            painter.rect_filled(rect, 3.0, c.accent);
            painter.text(
                rect.center(),
                egui::Align2::CENTER_CENTER,
                text,
                egui::FontId::proportional(12.0),
                c.on_accent,
            );
            ctx.request_repaint();
        }
    }
}

impl CommanderApp {
    fn dialogs_ui(&mut self, ctx: &egui::Context) {
        // Overwrite prompt (from pending transfer) takes precedence.
        if let Some(p) = &self.pending {
            if let Some(prompt) = &p.prompt {
                let mut decision: Option<(Decision, Option<String>)> = None;
                let mut rename_text = prompt.entry.name.clone();
                let (src_name, src_size, src_date) = (
                    prompt.src.path.clone(),
                    prompt.entry.size,
                    prompt.entry.modified,
                );
                let (dst_size, dst_date, can_append) = (
                    prompt.dst_existing.size,
                    prompt.dst_existing.modified,
                    prompt.can_append,
                );
                egui::Window::new("Total Commander")
                    .collapsible(false)
                    .resizable(false)
                    .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                    .show(ctx, |ui| {
                        ui.label("將檔案:");
                        ui.label(format!(
                            "{src_name}\n{} 位元組, {}",
                            thousands(src_size),
                            fmt_date(src_date)
                        ));
                        ui.label("⬆ 替換為:");
                        ui.label(format!(
                            "{} 位元組, {}",
                            thousands(dst_size),
                            fmt_date(dst_date)
                        ));
                        if src_date > dst_date {
                            ui.label("（來源較新）");
                        } else if dst_date > src_date {
                            ui.label("（目的較新）");
                        }
                        ui.horizontal(|ui| {
                            if ui.button("替換(O)").clicked() {
                                decision = Some((Decision::Replace, None));
                            }
                            if ui.button("全部替換(A)").clicked() {
                                decision = Some((Decision::ReplaceAll, None));
                            }
                            if ui.button("跳過(S)").clicked() {
                                decision = Some((Decision::Skip, None));
                            }
                        });
                        ui.horizontal(|ui| {
                            if ui.button("取消(C)").clicked() {
                                decision = Some((Decision::Cancel, None));
                            }
                            if ui.button("全部跳過(K)").clicked() {
                                decision = Some((Decision::SkipAll, None));
                            }
                            if ui
                                .add_enabled(can_append, egui::Button::new("附加(P)"))
                                .clicked()
                            {
                                decision = Some((Decision::Append, None));
                            }
                        });
                        if !can_append {
                            ui.small("附加只支援本機檔案對本機檔案");
                        }
                        ui.horizontal(|ui| {
                            ui.label("重新命名(R):");
                            ui.text_edit_singleline(&mut rename_text);
                            if ui.button("確定").clicked() {
                                decision = Some((Decision::Rename, Some(rename_text.clone())));
                            }
                        });
                    });
                if let Some((d, name)) = decision {
                    self.decide_overwrite(d, name);
                }
                return;
            }
        }

        let Some(dialog) = &mut self.dialog else {
            return;
        };
        match dialog {
            Dialog::Transfer {
                from,
                move_,
                dst_text,
                mask,
                policy,
                options_open,
                adb_upload,
            } => {
                let from = *from;
                let move_ = *move_;
                let adb_upload = *adb_upload;
                let count = self.panes[from].selected.len();
                let title = if adb_upload {
                    "上傳".to_string()
                } else if move_ {
                    format!("將這 {count} 個檔案(夾)移動到:")
                } else {
                    format!("將這 {count} 個檔案(夾)複製到:")
                };
                let mut action: Option<bool> = None; // Some(via_queue)
                let mut cancel = false;
                egui::Window::new(title)
                    .collapsible(false)
                    .resizable(false)
                    .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                    .show(ctx, |ui| {
                        if adb_upload {
                            ui.label(format!("上傳 -> {}", self.panes[1 - from].location.path));
                            ui.label("上傳為:");
                        }
                        ui.add(egui::TextEdit::singleline(dst_text).desired_width(420.0));
                        if !adb_upload {
                            ui.label("僅此類型的檔案(Y):");
                            ui.add(egui::TextEdit::singleline(mask).desired_width(420.0));
                            ui.add_enabled(
                                false,
                                egui::Checkbox::new(&mut false, "複製 NTFS 權限 (未支援)"),
                            );
                        }
                        ui.horizontal(|ui| {
                            if ui.button("確定").clicked() {
                                action = Some(false);
                            }
                            if !adb_upload && ui.button("F2 隊列(Q)").clicked() {
                                action = Some(true);
                            }
                            if !adb_upload {
                                ui.menu_button("資料夾目錄(T)", |ui| {
                                    if ui.button("左窗格").clicked() {
                                        *dst_text = self.panes[0].location.path.clone();
                                        ui.close_menu();
                                    }
                                    if ui.button("右窗格").clicked() {
                                        *dst_text = self.panes[1].location.path.clone();
                                        ui.close_menu();
                                    }
                                    for root in self.roots.clone() {
                                        if ui.button(&root).clicked() {
                                            *dst_text = root;
                                            ui.close_menu();
                                        }
                                    }
                                    for dev in self.devices.clone() {
                                        if ui.button(dev.label()).clicked() {
                                            *dst_text = dev.root_location().path;
                                            ui.close_menu();
                                        }
                                    }
                                });
                            }
                            if ui.button("取消").clicked() {
                                cancel = true;
                            }
                        });
                        if !adb_upload {
                            if ui
                                .button(if *options_open {
                                    "選項 <<"
                                } else {
                                    "選項 >>"
                                })
                                .clicked()
                            {
                                *options_open = !*options_open;
                            }
                            if *options_open {
                                ui.horizontal(|ui| {
                                    ui.label("覆蓋政策:");
                                    ui.radio_value(policy, OverwritePolicy::Ask, "詢問用戶");
                                    ui.radio_value(policy, OverwritePolicy::ReplaceAll, "全部替換");
                                    ui.radio_value(policy, OverwritePolicy::SkipAll, "全部跳過");
                                });
                                ui.small("NTFS 權限與時間戳保留：未支援");
                            }
                        }
                        if ctx.input(|i| i.key_pressed(egui::Key::Enter)) {
                            action = Some(false);
                        }
                        if !adb_upload && ctx.input(|i| i.key_pressed(egui::Key::F2)) {
                            action = Some(true);
                        }
                        if ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
                            cancel = true;
                        }
                    });
                if cancel {
                    self.dialog = None;
                } else if let Some(via_queue) = action {
                    let (dst_text, mask, policy) = match self.dialog.take() {
                        Some(Dialog::Transfer {
                            dst_text,
                            mask,
                            policy,
                            ..
                        }) => (dst_text, mask, policy),
                        _ => return,
                    };
                    let names = self.panes[from].selected.clone();
                    let dst_dir = Location {
                        endpoint: self.panes[1 - from].location.endpoint.clone(),
                        path: dst_text
                            .trim()
                            .trim_end_matches("\\*.*")
                            .trim_end_matches("/*.*")
                            .to_string(),
                    };
                    self.start_transfer(from, names, move_, dst_dir, policy, &mask, via_queue);
                }
            }
            Dialog::Mkdir { pane, name } => {
                let pane = *pane;
                let mut done = false;
                let mut cancel = false;
                egui::Window::new("新資料夾")
                    .collapsible(false)
                    .resizable(false)
                    .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                    .show(ctx, |ui| {
                        ui.text_edit_singleline(name);
                        ui.horizontal(|ui| {
                            if ui.button("確定").clicked() {
                                done = true;
                            }
                            if ui.button("取消").clicked() {
                                cancel = true;
                            }
                        });
                        if ctx.input(|i| i.key_pressed(egui::Key::Enter)) {
                            done = true;
                        }
                        if ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
                            cancel = true;
                        }
                    });
                if done && !name.trim().is_empty() {
                    let loc = self.panes[pane].location.join(name.trim());
                    match self.session.execute(Command::Mkdir { location: loc }) {
                        Ok(_) => self.reload(pane),
                        Err(e) => self.status = format!("建立資料夾失敗：{e}"),
                    }
                    self.dialog = None;
                } else if cancel {
                    self.dialog = None;
                }
            }
            Dialog::Rename { pane, old, name } => {
                let (pane, old) = (*pane, old.clone());
                let mut done = false;
                let mut cancel = false;
                egui::Window::new("重新命名")
                    .collapsible(false)
                    .resizable(false)
                    .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                    .show(ctx, |ui| {
                        ui.text_edit_singleline(name);
                        ui.horizontal(|ui| {
                            if ui.button("確定").clicked() {
                                done = true;
                            }
                            if ui.button("取消").clicked() {
                                cancel = true;
                            }
                        });
                        if ctx.input(|i| i.key_pressed(egui::Key::Enter)) {
                            done = true;
                        }
                        if ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
                            cancel = true;
                        }
                    });
                if done {
                    let new_name = name.trim().to_string();
                    if !new_name.is_empty() && new_name != old {
                        if self.panes[pane].entries.iter().any(|e| e.name == new_name) {
                            self.status = "同名項目已存在".into();
                        } else {
                            let from_loc = self.panes[pane].location.join(&old);
                            let to_loc = self.panes[pane].location.join(&new_name);
                            match self.session.rename(&from_loc, &to_loc) {
                                Ok(()) => {
                                    self.reload(pane);
                                    self.panes[pane].selected = vec![new_name];
                                }
                                Err(e) => self.status = format!("重新命名失敗：{e}"),
                            }
                        }
                    }
                    self.dialog = None;
                } else if cancel {
                    self.dialog = None;
                }
            }
            Dialog::Delete {
                pane,
                names,
                nonempty,
                delete_all: _,
                stage,
            } => {
                let pane = *pane;
                match stage {
                    0 => {
                        let mut yes = false;
                        let mut no = false;
                        egui::Window::new("刪除")
                            .collapsible(false)
                            .resizable(false)
                            .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                            .show(ctx, |ui| {
                                ui.label(format!("確實要刪除這 {} 個檔案(夾)嗎？", names.len()));
                                for n in names.iter().take(10) {
                                    ui.label(n);
                                }
                                ui.horizontal(|ui| {
                                    if ui.button("是").clicked() {
                                        yes = true;
                                    }
                                    if ui.button("否").clicked() {
                                        no = true;
                                    }
                                    if ui.button("取消").clicked() {
                                        no = true;
                                    }
                                });
                            });
                        if yes {
                            // Collect non-empty dirs to ask about (TC).
                            let mut ne = Vec::new();
                            for n in names.clone() {
                                let entry = self.panes[pane]
                                    .entries
                                    .iter()
                                    .find(|e| e.name == n)
                                    .cloned();
                                if let Some(e) = entry {
                                    if e.is_dir {
                                        let loc = self.panes[pane].location.join(&n);
                                        if self.session.list_dir(&loc).is_ok_and(|l| !l.is_empty())
                                        {
                                            ne.push(n);
                                        }
                                    }
                                }
                            }
                            if let Some(Dialog::Delete {
                                nonempty, stage, ..
                            }) = &mut self.dialog
                            {
                                *nonempty = ne;
                                *stage = 1;
                            }
                            self.advance_delete();
                        } else if no {
                            self.dialog = None;
                        }
                    }
                    1 => {
                        // Non-empty prompt for the first remaining dir.
                        let Some(dir) = nonempty.first().cloned() else {
                            return;
                        };
                        let mut choice: Option<u8> = None; // 0 delete,1 all,2 skip,3 cancel
                        egui::Window::new("刪除")
                            .collapsible(false)
                            .resizable(false)
                            .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                            .show(ctx, |ui| {
                                ui.label(format!(
                                    "資料夾 {dir} 不是空的，要刪除它及其中所有檔案和子資料夾嗎？"
                                ));
                                ui.horizontal(|ui| {
                                    if ui.button("刪除").clicked() {
                                        choice = Some(0);
                                    }
                                    if ui.button("全部刪除").clicked() {
                                        choice = Some(1);
                                    }
                                    if ui.button("跳過").clicked() {
                                        choice = Some(2);
                                    }
                                    if ui.button("取消").clicked() {
                                        choice = Some(3);
                                    }
                                });
                            });
                        if let Some(choice) = choice {
                            match choice {
                                3 => self.dialog = None,
                                2 => {
                                    if let Some(Dialog::Delete {
                                        names, nonempty, ..
                                    }) = &mut self.dialog
                                    {
                                        names.retain(|n| n != &dir);
                                        nonempty.remove(0);
                                    }
                                    self.advance_delete();
                                }
                                1 => {
                                    if let Some(Dialog::Delete {
                                        nonempty,
                                        delete_all,
                                        ..
                                    }) = &mut self.dialog
                                    {
                                        *delete_all = true;
                                        nonempty.clear();
                                    }
                                    self.advance_delete();
                                }
                                _ => {
                                    if let Some(Dialog::Delete { nonempty, .. }) = &mut self.dialog
                                    {
                                        nonempty.remove(0);
                                    }
                                    self.advance_delete();
                                }
                            }
                        }
                    }
                    _ => {}
                }
            }
            Dialog::AbortConfirm { ids, label } => {
                let label = label.clone();
                let ids = ids.clone();
                let mut yes = false;
                let mut no = false;
                egui::Window::new("用戶中止！")
                    .collapsible(false)
                    .resizable(false)
                    .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                    .show(ctx, |ui| {
                        ui.label(format!("確定要中止{label}嗎？"));
                        ui.horizontal(|ui| {
                            if ui.button("確定").clicked() {
                                yes = true;
                            }
                            if ui.button("取消").clicked() {
                                no = true;
                            }
                        });
                    });
                if yes {
                    for id in ids {
                        let _ = self.session.execute(Command::CancelTask { id });
                    }
                    if self.paused {
                        let _ = self.session.execute(Command::ResumeQueue);
                        self.paused = false;
                    }
                    self.dialog = None;
                } else if no {
                    self.dialog = None;
                }
            }
        }
    }

    fn advance_delete(&mut self) {
        let Some(Dialog::Delete {
            pane,
            names,
            nonempty,
            stage,
            ..
        }) = &mut self.dialog
        else {
            return;
        };
        if !nonempty.is_empty() {
            *stage = 1;
            return;
        }
        let (pane, names) = (*pane, names.clone());
        self.dialog = None;
        if names.is_empty() {
            self.status = "沒有刪除任何項目".into();
            return;
        }
        // Expand dirs depth-first into delete tasks (children first).
        let mut ids = Vec::new();
        for name in &names {
            let loc = self.panes[pane].location.join(name);
            self.enqueue_delete_recursive(&loc, &mut ids);
        }
        self.panes[pane].selected.clear();
        self.foreground = Some(Foreground {
            ids,
            title: "正在刪除".into(),
            backgrounded: false,
        });
    }

    fn enqueue_delete_recursive(&mut self, loc: &Location, ids: &mut Vec<TaskId>) {
        if let Ok(children) = self.session.list_dir(loc) {
            for child in children {
                let child_loc = loc.join(&child.name);
                if child.is_dir {
                    self.enqueue_delete_recursive(&child_loc, ids);
                } else if let Ok(new) = self.session.execute(Command::Delete {
                    location: child_loc,
                }) {
                    ids.extend(new);
                }
            }
        }
        if let Ok(new) = self.session.execute(Command::Delete {
            location: loc.clone(),
        }) {
            ids.extend(new);
        }
    }
}

impl CommanderApp {
    fn btm_ui(&mut self, ctx: &egui::Context) {
        if !self.btm_open {
            return;
        }
        let c = self.colors();
        let speed = self.speed_kbps();
        let current = self.running_task().cloned();
        let title = current
            .as_ref()
            .map(task_title)
            .unwrap_or_else(|| "背景傳輸管理員".into());
        let mut open = true;
        egui::Window::new(title)
            .id(egui::Id::new("btm"))
            .open(&mut open)
            .default_pos([40.0, 40.0])
            .default_size([520.0, 320.0])
            .resizable(true)
            .collapsible(false)
            .show(ctx, |ui| {
                if let Some(err) = self.last_error.clone() {
                    ui.horizontal(|ui| {
                        ui.colored_label(egui::Color32::RED, &err);
                        if ui.button("知道了").clicked() {
                            self.last_error = None;
                        }
                    });
                }
                // Top: current file progress.
                if let Some(t) = &current {
                    ui.label(task_label(t));
                    let pct = t.percent().unwrap_or(0.0) as f32 / 100.0;
                    ui.add(
                        egui::ProgressBar::new(pct)
                            .fill(c.progress)
                            .text(format!("{:.0}%", pct * 100.0)),
                    );
                    let eta = match (t.total, speed) {
                        (Some(total), s) if s > 0.0 && total > t.transferred => {
                            let secs = (total - t.transferred) as f64 / 1024.0 / s;
                            if secs >= 60.0 {
                                format!("，{:.0} 分鐘", secs / 60.0)
                            } else {
                                format!("，{secs:.0} 秒")
                            }
                        }
                        _ => String::new(),
                    };
                    ui.label(format!(
                        "{:.1} KB/秒{}　{} / {}",
                        speed,
                        eta,
                        thousands(t.transferred),
                        t.total.map(thousands).unwrap_or_else(|| "?".into())
                    ));
                } else {
                    ui.label("佇列是空的");
                }
                ui.separator();
                // Middle: queue list in insertion order.
                let list_height = (ui.available_height() - 40.0).max(60.0);
                egui::ScrollArea::vertical()
                    .id_salt("btm-list")
                    .max_height(list_height)
                    .auto_shrink([false, false])
                    .show(ui, |ui| {
                        for id in self.task_order.clone() {
                            let Some(t) = self.tasks.get(&id) else {
                                continue;
                            };
                            let selected = self.btm_selected == Some(id);
                            let resp = ui.selectable_label(selected, task_label(t));
                            if resp.clicked() {
                                self.btm_selected = Some(id);
                            }
                        }
                    });
                ui.separator();
                // Bottom: + menu / - remove / pause / speed limit.
                ui.horizontal(|ui| {
                    ui.menu_button("+", |ui| {
                        if ui.button("添加選定的項目進行複製").clicked() {
                            ui.close_menu();
                            let from = self.active;
                            let names = self.panes[from].selected.clone();
                            if names.is_empty() {
                                self.status = "先在窗格選取項目".into();
                            } else {
                                let dst = self.panes[1 - from].location.clone();
                                self.start_transfer(
                                    from,
                                    names,
                                    false,
                                    dst,
                                    OverwritePolicy::Ask,
                                    "",
                                    true,
                                );
                            }
                        }
                        if ui.button("添加選定的項目進行移動").clicked() {
                            ui.close_menu();
                            let from = self.active;
                            let names = self.panes[from].selected.clone();
                            if names.is_empty() {
                                self.status = "先在窗格選取項目".into();
                            } else {
                                let dst = self.panes[1 - from].location.clone();
                                self.start_transfer(
                                    from,
                                    names,
                                    true,
                                    dst,
                                    OverwritePolicy::Ask,
                                    "",
                                    true,
                                );
                            }
                        }
                        ui.add_enabled(false, egui::Button::new("添加網址進行下載（未支援）"));
                    });
                    if ui.button("-").on_hover_text("移除選定任務").clicked() {
                        if let Some(id) = self.btm_selected {
                            self.dialog = Some(Dialog::AbortConfirm {
                                ids: vec![id],
                                label: format!("任務 {id}"),
                            });
                        } else {
                            self.status = "先在佇列清單選一筆".into();
                        }
                    }
                    if ui
                        .button(if self.paused { "開始" } else { "暫停" })
                        .clicked()
                    {
                        self.toggle_pause();
                    }
                    let mut changed = false;
                    changed |= ui.checkbox(&mut self.speed_limit_on, "速度限制").changed();
                    changed |= ui
                        .add(
                            egui::TextEdit::singleline(&mut self.speed_limit_kbps)
                                .desired_width(50.0),
                        )
                        .changed();
                    ui.label("kB/s");
                    if changed {
                        self.apply_speed_limit();
                    }
                });
            });
        if !open {
            self.btm_open = false;
        }
    }

    fn foreground_ui(&mut self, ctx: &egui::Context) {
        let Some(fg) = self
            .foreground
            .as_ref()
            .map(|f| (f.ids.clone(), f.title.clone(), f.backgrounded))
        else {
            return;
        };
        let (fg_ids, fg_title, fg_backgrounded) = fg;
        let remaining: Vec<TaskId> = fg_ids
            .iter()
            .copied()
            .filter(|id| self.tasks.contains_key(id))
            .collect();
        if remaining.is_empty() {
            self.foreground = None;
            self.reload(0);
            self.reload(1);
            return;
        }
        let c = self.colors();
        let speed = self.speed_kbps();
        let total_tasks = fg_ids.len();
        let done_tasks = total_tasks - remaining.len();
        let current = remaining
            .iter()
            .filter_map(|id| self.tasks.get(id))
            .find(|t| t.status == TaskStatus::Running)
            .or_else(|| remaining.iter().filter_map(|id| self.tasks.get(id)).next())
            .cloned();
        let (sum_done, sum_total): (u64, u64) = remaining
            .iter()
            .filter_map(|id| self.tasks.get(id))
            .fold((0, 0), |(d, t), task| {
                (d + task.transferred, t + task.total.unwrap_or(0))
            });
        let overall_pct = if sum_total > 0 {
            (sum_done as f32 / sum_total as f32).min(1.0)
        } else {
            done_tasks as f32 / total_tasks.max(1) as f32
        };

        if fg_backgrounded {
            // Small floating window: title carries percent + action.
            let mut restore = false;
            let mut pause_clicked = false;
            egui::Window::new(format!("{:.0}%（{}）", overall_pct * 100.0, fg_title))
                .id(egui::Id::new("fg-mini"))
                .default_pos([40.0, 500.0])
                .resizable(false)
                .collapsible(false)
                .show(ctx, |ui| {
                    ui.add(egui::ProgressBar::new(overall_pct).fill(c.progress));
                    ui.horizontal(|ui| {
                        if ui
                            .button(if self.paused { "開始" } else { "暫停" })
                            .clicked()
                        {
                            pause_clicked = true;
                        }
                        if ui.button("⤢").on_hover_text("回前景").clicked() {
                            restore = true;
                        }
                    });
                });
            if pause_clicked {
                self.toggle_pause();
            }
            if restore {
                if let Some(fg) = &mut self.foreground {
                    fg.backgrounded = false;
                }
            }
            return;
        }

        let title = fg_title.clone();
        let mut action: Option<u8> = None; // 0 pause, 1 abort, 2 background
        egui::Window::new(title)
            .id(egui::Id::new("fg-dialog"))
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
            .show(ctx, |ui| {
                if let Some(t) = &current {
                    ui.label(task_label(t));
                    let pct = t.percent().unwrap_or(0.0) as f32 / 100.0;
                    ui.label("目前檔案:");
                    ui.add(
                        egui::ProgressBar::new(pct)
                            .fill(c.progress)
                            .text(format!("{:.0}%", pct * 100.0)),
                    );
                }
                ui.label("整體:");
                ui.add(
                    egui::ProgressBar::new(overall_pct)
                        .fill(c.progress)
                        .text(format!("{:.0}%", overall_pct * 100.0)),
                );
                ui.label(format!(
                    "{}/{}　{:.1} MB / {:.1} MB　{:.1} KB/秒",
                    done_tasks + 1.min(remaining.len()),
                    total_tasks,
                    sum_done as f64 / 1_048_576.0,
                    sum_total as f64 / 1_048_576.0,
                    speed
                ));
                ui.horizontal(|ui| {
                    if ui
                        .button(if self.paused { "開始" } else { "暫停" })
                        .clicked()
                    {
                        action = Some(0);
                    }
                    if ui.button("取消").clicked() {
                        action = Some(1);
                    }
                    if ui.button("後台 (B)").clicked() {
                        action = Some(2);
                    }
                });
                if ctx.input(|i| i.key_pressed(egui::Key::B)) {
                    action = Some(2);
                }
            });
        match action {
            Some(0) => self.toggle_pause(),
            Some(1) => {
                self.dialog = Some(Dialog::AbortConfirm {
                    ids: remaining,
                    label: "這批傳輸".into(),
                });
            }
            Some(2) => {
                if let Some(fg) = &mut self.foreground {
                    fg.backgrounded = true;
                }
            }
            _ => {}
        }
    }
}

#[cfg(test)]
mod layout_tests {
    use super::*;

    /// Regression: panes allocated inside a horizontal row must stack
    /// their children top-down and fill the central height, not lay
    /// out left-to-right in one squeezed line (allocate_ui inherits
    /// the parent layout).
    #[test]
    fn pane_allocation_stacks_vertically_full_height() {
        let ctx = egui::Context::default();
        let mut pane_rects = Vec::new();
        let mut label_rects = Vec::new();
        let input = egui::RawInput {
            screen_rect: Some(egui::Rect::from_min_size(
                egui::Pos2::ZERO,
                egui::vec2(1000.0, 700.0),
            )),
            ..Default::default()
        };
        let _ = ctx.run(input, |ctx| {
            egui::CentralPanel::default().show(ctx, |ui| {
                let avail = ui.available_rect_before_wrap();
                let (left, right) = split_pane_rects(avail);
                for rect in [left, right] {
                    pane_rects.push(rect);
                    let mut child = ui.new_child(
                        egui::UiBuilder::new()
                            .max_rect(rect)
                            .layout(egui::Layout::top_down(egui::Align::Min)),
                    );
                    label_rects.push(child.label("drive bar").rect);
                    label_rects.push(child.label("path bar").rect);
                    // Scroll area must take the remaining height.
                    let height = (child.available_height() - 22.0).max(60.0);
                    label_rects.push(
                        egui::ScrollArea::vertical()
                            .max_height(height)
                            .auto_shrink([false, false])
                            .show(&mut child, |ui| {
                                ui.label("entry");
                            })
                            .inner_rect,
                    );
                    label_rects.push(child.label("status").rect);
                }
            });
        });
        assert_eq!(pane_rects.len(), 2);
        for rect in &pane_rects {
            assert!(rect.height() > 600.0, "pane height {}", rect.height());
            assert!(rect.width() > 400.0, "pane width {}", rect.width());
        }
        // Children of the first pane stack vertically, same left edge,
        // and the scroll area fills most of the pane height.
        assert!(label_rects[1].top() > label_rects[0].bottom());
        assert!(label_rects[2].top() > label_rects[1].bottom());
        assert!(
            label_rects[2].height() > 500.0,
            "scroll {}",
            label_rects[2].height()
        );
        assert!(label_rects[3].top() > label_rects[2].bottom());
        assert!((label_rects[1].left() - label_rects[0].left()).abs() < 1.0);
        // Second pane starts right of the first.
        assert!(label_rects[4].left() > pane_rects[0].right());
    }
}
