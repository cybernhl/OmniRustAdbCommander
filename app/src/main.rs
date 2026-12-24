#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

fn main() -> Result<(), eframe::Error> {
    let options = eframe::NativeOptions {
        viewport: eframe::egui::ViewportBuilder::default()
            .with_inner_size([1280.0, 860.0])
            .with_title("OmniRustAdbCommander"),
        ..Default::default()
    };
    eframe::run_native(
        "OmniRustAdbCommander",
        options,
        Box::new(|cc| Ok(Box::new(shared::CommanderApp::new(cc)))),
    )
}
