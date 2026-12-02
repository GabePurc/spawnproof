// One dashboard for each daemon. With the app staying in the tray, opening the dashboard again (`spawnproof dashboard`,
// say) mustn't start a second one beside it: it asks the one that's running to open its window, and goes away.
//
// The running app listens on a socket of its own beside the daemon's, so a dashboard of another daemon (a trial one with
// its own SPAWNPROOF_HOME) is left alone.

use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::PathBuf;
use std::sync::OnceLock;
use std::thread;
use std::time::Duration;
use tauri::AppHandle;

/// This app's socket, once it has one: deleted when the app quits.
static MINE: OnceLock<PathBuf> = OnceLock::new();

pub enum Claim {
    /// This is the daemon's dashboard. The listener hears later starts; there's none if the socket couldn't be made, and
    /// then a later start can't find this one.
    Mine(Option<UnixListener>),
    /// Another dashboard is running, and has been told about this start.
    Theirs,
}

/// Finds out whether a dashboard of this daemon is running already. If one is, it's asked to open its window when
/// `open` says so (a start for the tray alone, at login, doesn't).
pub fn claim(open: bool) -> Claim {
    let path = crate::socket().with_file_name("dashboard.sock");
    if let Ok(mut other) = UnixStream::connect(&path) {
        let _ = other.write_all(if open { b"open\n" } else { b"here\n" });
        return Claim::Theirs;
    }
    // Nobody's listening: a socket file still there was left by a dashboard that crashed.
    let _ = fs::remove_file(&path);
    if let Some(folder) = path.parent() {
        let _ = fs::create_dir_all(folder);
    }
    match UnixListener::bind(&path) {
        Ok(listener) => {
            let _ = MINE.set(path);
            Claim::Mine(Some(listener))
        }
        Err(e) => {
            eprintln!("spawnproof-dashboard: couldn't listen on {} ({e}): opening the dashboard again will start another", path.display());
            Claim::Mine(None)
        }
    }
}

/// Opens the window whenever a later start asks.
pub fn listen(listener: UnixListener, app: AppHandle) {
    thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
            let mut line = String::new();
            if BufReader::new(stream).read_line(&mut line).is_ok() && line.trim() == "open" {
                crate::open_window(&app, None);
            }
        }
    });
}

/// The app is quitting: the next start is the first again.
pub fn release() {
    if let Some(path) = MINE.get() {
        let _ = fs::remove_file(path);
    }
}
