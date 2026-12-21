#[tokio::main]
async fn main() -> Result<(), eframe::Error> {
    let options = eframe::NativeOptions {
        viewport: eframe::egui::ViewportBuilder::default()
            .with_inner_size([1280.0, 900.0])
            .with_title("OmniRustAdbCommander"),
        ..Default::default()
    };
    eframe::run_native("OmniRustAdbCommander", options, Box::new(|cc| { Ok(Box::new(shared::AdbExplorerApp::new(cc))) }))
}
