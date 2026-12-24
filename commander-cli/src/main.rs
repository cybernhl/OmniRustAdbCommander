//! Headless second consumer of commander-core. Its job is to prove the
//! core boundary is not tied to Compose: same Command/Event surface, no UI.
//!
//! Usage:
//!   commander-cli devices
//!   commander-cli ls <path | adb:<serial>:<path>>
//!   commander-cli cp <src> <dst-dir>     (either side may be adb:<serial>:<path>)
//!   commander-cli restart-adb

use commander_core::{Command, Event, Location, Session};
use std::process::ExitCode;

fn parse_location(arg: &str) -> Location {
    if let Some(rest) = arg.strip_prefix("adb:") {
        if let Some((serial, path)) = rest.split_once(':') {
            return Location::adb(serial, path);
        }
    }
    Location::local(arg)
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let (session, events) = Session::new();
    let result = run(&session, &events, &args);
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("error: {message}");
            ExitCode::FAILURE
        }
    }
}

fn run(
    session: &Session,
    events: &std::sync::mpsc::Receiver<Event>,
    args: &[String],
) -> Result<(), String> {
    match args.first().map(String::as_str) {
        Some("devices") => {
            for device in session.devices().map_err(|e| e.0)? {
                println!("{}\t{}", device.serial, device.state);
            }
            Ok(())
        }
        Some("ls") => {
            let location = parse_location(args.get(1).ok_or("usage: ls <path>")?);
            for entry in session.list_dir(&location).map_err(|e| e.0)? {
                let kind = if entry.is_dir { "<DIR>" } else { "" };
                println!("{:>12} {:<6} {}", entry.size, kind, entry.name);
            }
            Ok(())
        }
        Some("cp") => {
            let src = parse_location(args.get(1).ok_or("usage: cp <src> <dst-dir>")?);
            let dst_dir = parse_location(args.get(2).ok_or("usage: cp <src> <dst-dir>")?);
            let ids = session
                .execute(Command::EnqueueCopy {
                    src,
                    dst_dir,
                    dst_name: None,
                })
                .map_err(|e| e.0)?;
            let mut remaining = ids.len();
            while remaining > 0 {
                match events.recv().map_err(|e| e.to_string())? {
                    Event::TaskProgress {
                        id,
                        transferred,
                        total,
                    } => match total {
                        Some(total) if total > 0 => {
                            print!("\rtask {id}: {transferred}/{total} bytes")
                        }
                        _ => print!("\rtask {id}: {transferred} bytes"),
                    },
                    Event::TaskFinished { id } => {
                        println!("\rtask {id}: finished            ");
                        remaining -= 1;
                    }
                    Event::TaskFailed { id, message } => {
                        return Err(format!("task {id} failed: {message}"));
                    }
                    Event::TaskCancelled { id } => {
                        return Err(format!("task {id} cancelled"));
                    }
                    _ => {}
                }
            }
            Ok(())
        }
        Some("restart-adb") => {
            session
                .execute(Command::RestartAdbServer)
                .map_err(|e| e.0)?;
            println!("adb server restarted");
            Ok(())
        }
        _ => Err("usage: commander-cli <devices|ls|cp|restart-adb> ...".into()),
    }
}
