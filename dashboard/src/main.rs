// Spawnproof's dashboard: a window onto the machine's Spawnproof daemon. It shows the projects Spawnproof knows of, the
// queue as it changes, and past test runs with their checks and screenshots, and it does what the `spawnproof` command
// can without a terminal: run tests again, pause and set the queue, watch repos, and stop what's stuck. With its window
// closed it stays in the system tray, where its icon shows the queue at a glance, and it puts a notice on the desktop
// when tests fail.
//
// The app is a client of the daemon, like the `spawnproof` command: it talks to the same socket, one JSON object per
// line, and asks only for what the command could. The window (ui/) is plain HTML and JavaScript; this side passes its
// requests on, follows the daemon's live status, and serves the kept runs' screenshots to it.

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod instance;
mod notices;
mod settings;
mod tray;

use serde_json::{json, Value};
use std::borrow::Cow;
use std::io::{self, BufRead, BufReader, Write};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::thread;
use std::time::{Duration, Instant};
use tauri::http::{Request, Response, StatusCode};
use tauri::{AppHandle, Emitter, Manager, RunEvent, WebviewWindowBuilder};

use std::os::unix::net::UnixStream;

// The daemon's socket is a Unix domain socket; Windows comes later (the roadmap's last item).
#[cfg(not(unix))]
compile_error!("The dashboard works on Linux and macOS so far.");

/// What the window may ask the daemon: what it shows, then what its buttons do. Anything else is turned down here, so a
/// page that went wrong can't stop the daemon, say.
const ALLOWED: &[&str] = &[
    "status", "projects", "runs", "run", // What it shows.
    "pause", "resume", "set", // The queue.
    "rerun", "stop-rerun", "rerun-log", // Tests run again.
    "stop-game", // A game that's stuck.
    "watch", "unwatch", "test-pr", "stop-pr", // Watched repos.
];

/// The settings the window changes: the queue's game slots and the hidden display. The rest stay with `spawnproof config`.
const SETTINGS: &[&str] = &["slots", "display"];

/// Whether the window may ask this of the daemon; if not, why not.
fn allowed(request: &Value) -> Result<(), String> {
    let kind = request.get("type").and_then(Value::as_str).unwrap_or_default();
    if !ALLOWED.contains(&kind) {
        return Err(format!("the dashboard doesn't ask Spawnproof for '{kind}'"));
    }
    if kind == "set" {
        let key = request.get("key").and_then(Value::as_str).unwrap_or_default();
        if !SETTINGS.contains(&key) {
            return Err(format!("the dashboard doesn't change the setting '{key}' (spawnproof config does)"));
        }
    }
    Ok(())
}

/// Where the daemon keeps past runs, from its status: screenshots are served only from in there.
struct RunsFolder(Mutex<Option<PathBuf>>);

/// What the window should show once it has opened: the run a notice was about, clicked while the window was closed.
struct Opening(Mutex<Option<Value>>);

/// Why the tray icon couldn't be shown, if it couldn't, for the Settings page.
struct TrayProblem(Mutex<Option<String>>);

pub(crate) fn env(name: &str) -> Option<String> {
    std::env::var(name).ok().filter(|v| !v.trim().is_empty())
}

/// The daemon's socket, found the way the `spawnproof` command finds it (its Dirs class). `spawnproof dashboard` says
/// where it is in SPAWNPROOF_SOCKET, which also covers a SPAWNPROOF_HOME of its own.
pub(crate) fn socket() -> PathBuf {
    if let Some(s) = env("SPAWNPROOF_SOCKET") {
        return PathBuf::from(s);
    }
    if let Some(home) = env("SPAWNPROOF_HOME") {
        return PathBuf::from(home).join("run").join("daemon.sock");
    }
    if cfg!(target_os = "linux") {
        if let Some(runtime) = env("XDG_RUNTIME_DIR") {
            return PathBuf::from(runtime).join("spawnproof").join("daemon.sock");
        }
    }
    state().join("run").join("daemon.sock")
}

fn state() -> PathBuf {
    if let Some(home) = env("SPAWNPROOF_HOME") {
        return PathBuf::from(home).join("state");
    }
    let home = PathBuf::from(env("HOME").unwrap_or_else(|| ".".into()));
    if cfg!(target_os = "macos") {
        return home.join("Library").join("Application Support").join("spawnproof");
    }
    env("XDG_STATE_HOME").map(PathBuf::from).unwrap_or_else(|| home.join(".local").join("state")).join("spawnproof")
}

/// Spawnproof's settings folder, as the command finds it (Dirs.config): the dashboard's own settings go beside the daemon's.
pub(crate) fn config() -> PathBuf {
    if let Some(home) = env("SPAWNPROOF_HOME") {
        return PathBuf::from(home).join("config");
    }
    if cfg!(target_os = "macos") {
        return state();
    }
    let home = PathBuf::from(env("HOME").unwrap_or_else(|| ".".into()));
    env("XDG_CONFIG_HOME").map(PathBuf::from).unwrap_or_else(|| home.join(".config")).join("spawnproof")
}

/// A connection to the daemon, past its welcome.
struct Connection {
    reader: BufReader<UnixStream>,
    writer: UnixStream,
    /// The daemon's version, from its welcome.
    version: String,
}

fn connect(timeout: Duration) -> io::Result<Connection> {
    let stream = UnixStream::connect(socket())?;
    stream.set_read_timeout(Some(timeout))?;
    let mut c = Connection { reader: BufReader::new(stream.try_clone()?), writer: stream, version: String::new() };
    let welcome = c.read()?;
    c.version = welcome.get("version").and_then(Value::as_str).unwrap_or("?").to_string();
    Ok(c)
}

impl Connection {
    fn send(&mut self, message: &Value) -> io::Result<()> {
        let mut line = message.to_string();
        line.push('\n');
        self.writer.write_all(line.as_bytes())
    }

    fn read(&mut self) -> io::Result<Value> {
        let mut line = String::new();
        loop {
            line.clear();
            if self.reader.read_line(&mut line)? == 0 {
                return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "Spawnproof closed the connection"));
            }
            if !line.trim().is_empty() {
                return serde_json::from_str(&line).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e));
            }
        }
    }
}

/// One request and its reply; an error reply becomes the error.
fn call(request: &Value) -> Result<Value, String> {
    let mut c = connect(Duration::from_secs(30)).map_err(|e| format!("couldn't reach Spawnproof: {e}"))?;
    c.send(request).map_err(|e| e.to_string())?;
    let reply = c.read().map_err(|e| e.to_string())?;
    if reply.get("type").and_then(Value::as_str) == Some("error") {
        let message = reply.get("message").and_then(Value::as_str).unwrap_or("Spawnproof said no");
        if message.starts_with("unknown request") {
            return Err(format!(
                "Spawnproof {} is running, which is older than this dashboard and can't do that. It's replaced once its games are done: try again then",
                c.version
            ));
        }
        return Err(message.to_string());
    }
    Ok(reply)
}

/// The window's requests to the daemon.
#[tauri::command]
async fn daemon(mut request: Value) -> Result<Value, String> {
    allowed(&request)?;
    // Who's asking: a game stopped from here says so on its build's console.
    if let Some(fields) = request.as_object_mut() {
        fields.insert("by".into(), json!("the dashboard"));
    }
    tauri::async_runtime::spawn_blocking(move || call(&request)).await.map_err(|e| e.to_string())?
}

/// Opens a pull request's page in the browser. The address comes from the daemon's status, and only one that is a pull
/// request on GitHub is opened.
#[tauri::command]
fn open_link(url: String) -> Result<(), String> {
    if !is_pull_request(&url) {
        return Err("the dashboard only opens pull requests on GitHub".into());
    }
    let program = if cfg!(target_os = "macos") { "open" } else { "xdg-open" };
    let mut child = Command::new(program)
        .arg(&url)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("couldn't open {url} ({program}: {e})"))?;
    thread::spawn(move || {
        let _ = child.wait();
    });
    Ok(())
}

/// https://github.com/<owner>/<repo>/pull/<number>, and nothing more.
fn is_pull_request(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://github.com/") else { return false };
    let parts: Vec<&str> = rest.split('/').collect();
    let name = |s: &str| !s.is_empty() && s != "." && s != ".." && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'));
    parts.len() == 4 && name(parts[0]) && name(parts[1]) && parts[2] == "pull" && !parts[3].is_empty() && parts[3].chars().all(|c| c.is_ascii_digit())
}

/// Opens the window, or brings it forward if it's open already. `view` is what it should show: the run a notice was
/// about. An open window is told with an "open" event; a new one asks what to open as it starts (`opening`).
pub(crate) fn open_window(app: &AppHandle, view: Option<Value>) {
    let handle = app.clone();
    let opened = app.run_on_main_thread(move || {
        if let Some(window) = handle.get_webview_window("main") {
            let _ = window.unminimize();
            let _ = window.show();
            let _ = window.set_focus();
            if let Some(view) = view {
                let _ = handle.emit("open", view);
            }
            return;
        }
        *handle.state::<Opening>().0.lock().unwrap() = view;
        if let Err(e) = make_window(&handle) {
            eprintln!("spawnproof-dashboard: couldn't open the window: {e}");
        }
    });
    if let Err(e) = opened {
        eprintln!("spawnproof-dashboard: couldn't open the window: {e}");
    }
}

/// The window, as tauri.conf.json describes it. It isn't made at startup on its own: a start for the tray has none, and
/// with the tray on, closing it lets it go for good (a hidden one would keep its web view running), to be made again.
fn make_window(app: &AppHandle) -> tauri::Result<()> {
    WebviewWindowBuilder::from_config(app, &app.config().app.windows[0])?.build().map(|_| ())
}

/// What a window that just opened should show, if it was opened for something.
#[tauri::command]
fn opening(app: AppHandle) -> Option<Value> {
    app.state::<Opening>().0.lock().unwrap().take()
}

/// The app's own settings, for the Settings page.
#[tauri::command]
fn app_settings(app: AppHandle) -> Value {
    let now = *app.state::<settings::Store>().0.lock().unwrap();
    json!({
        "tray": now.tray && tray::showing(&app),
        "trayProblem": *app.state::<TrayProblem>().0.lock().unwrap(),
        "notices": now.notices,
        "startAtLogin": settings::starts_at_login(),
        "loginEntry": settings::login_entry(),
        "version": app.package_info().version.to_string(),
    })
}

/// Changes one of the app's settings, and answers with them all as they are then.
#[tauri::command]
fn set_app_setting(app: AppHandle, key: String, on: bool) -> Result<Value, String> {
    let mut now = *app.state::<settings::Store>().0.lock().unwrap();
    match key.as_str() {
        "tray" => {
            if on {
                let shown = tray::show(&app);
                *app.state::<TrayProblem>().0.lock().unwrap() = shown.clone().err();
                shown?;
            } else {
                tray::hide(&app);
                // Started at login, the app starts in the tray: without one there'd be nothing to see, or to quit.
                settings::start_at_login(false)?;
            }
            now.tray = on;
        }
        "notices" => now.notices = on,
        "startAtLogin" => {
            if on && !tray::showing(&app) {
                return Err("Turn the tray on first: started at login, the dashboard starts there, without its window.".into());
            }
            settings::start_at_login(on)?;
        }
        _ => return Err(format!("the dashboard has no setting '{key}'")),
    }
    *app.state::<settings::Store>().0.lock().unwrap() = now;
    settings::save(&now)?;
    Ok(app_settings(app))
}

/// The window closed with the tray on: the app stays. The first time, a notice says so, for a desktop whose tray is out
/// of sight (or that has none).
fn stays_in_the_tray(app: &AppHandle) {
    let mut now = *app.state::<settings::Store>().0.lock().unwrap();
    if now.told_about_tray || !now.notices {
        return;
    }
    now.told_about_tray = true;
    *app.state::<settings::Store>().0.lock().unwrap() = now;
    let _ = settings::save(&now);
    notices::tell(app, notices::Notice {
        title: "Spawnproof is still running".into(),
        body: "It stays in the tray, and tells you when tests fail. Quit it from its tray icon; its Settings page can turn the tray off.".into(),
        open: json!({ "name": "settings" }),
    });
}

/// Follows the daemon's status, a message a second, and hands each to the window as a "status" event. When the daemon
/// goes away (stopped, or replaced by a newer Spawnproof), the window hears "offline", and the daemon is started again
/// if none comes back, as a build would start it.
fn follow(app: AppHandle) {
    thread::spawn(move || {
        let mut started: Option<Instant> = None;
        let mut gone_since: Option<Instant> = None;
        let mut watching = notices::Watching::default();
        loop {
            let mut message = match follow_once(&app, &mut watching) {
                Ok(()) => "Spawnproof stopped".to_string(),
                Err(e) if matches!(e.kind(), io::ErrorKind::NotFound | io::ErrorKind::ConnectionRefused) => "Spawnproof isn't running".to_string(),
                Err(e) if e.kind() == io::ErrorKind::Unsupported => e.to_string(),
                Err(e) => format!("Lost touch with Spawnproof ({e})"),
            };
            let since = *gone_since.get_or_insert_with(Instant::now);
            // A daemon being replaced is back within a few seconds; one that isn't is started, at most every half minute.
            // `spawnproof start` also replaces an older Spawnproof, once its games are done.
            if since.elapsed() > Duration::from_secs(3) && started.is_none_or(|t| t.elapsed() > Duration::from_secs(30)) {
                started = Some(Instant::now());
                match start_daemon() {
                    Ok(()) => message.push_str(": starting it…"),
                    Err(problem) => message.push_str(&format!(", and it couldn't be started: {problem}")),
                }
            }
            tray::update(&app, tray::Glance::offline(&message));
            let _ = app.emit("offline", json!({ "message": message }));
            thread::sleep(Duration::from_secs(1));
            if connect(Duration::from_secs(5)).is_ok() {
                gone_since = None;
            }
        }
    });
}

fn follow_once(app: &AppHandle, watching: &mut notices::Watching) -> io::Result<()> {
    // A status comes every second: one that doesn't come in 15 means the daemon is stuck.
    let mut c = connect(Duration::from_secs(15))?;
    c.send(&json!({"type": "follow"}))?;
    loop {
        let status = c.read()?;
        if status.get("type").and_then(Value::as_str) == Some("error") {
            // A Spawnproof from before the dashboard, which doesn't know "follow".
            return Err(io::Error::new(io::ErrorKind::Unsupported, format!("Spawnproof {} is running, which is older than this dashboard", c.version)));
        }
        tray::update(app, tray::Glance::of(&status));
        if let Some(folder) = status.get("runsFolder").and_then(Value::as_str).map(PathBuf::from) {
            *app.state::<RunsFolder>().0.lock().unwrap() = Some(folder.clone());
            // Looked at even with notices off, so that turning them on doesn't bring up what failed before.
            let read = |id: &str| call(&json!({"type": "run", "id": id})).ok().and_then(|reply| reply.get("run").cloned());
            let failures = watching.look(&status, &folder, notices::run_ids(&folder), &read);
            if app.state::<settings::Store>().0.lock().unwrap().notices {
                for notice in failures {
                    notices::tell(app, notice);
                }
            }
        }
        if app.emit("status", &status).is_err() {
            return Ok(());
        }
    }
}

/// `spawnproof start`: the command `spawnproof dashboard` passed (one argument a line), or the installed one.
fn start_daemon() -> Result<(), String> {
    let command: Vec<String> = match env("SPAWNPROOF_START") {
        Some(lines) => lines.lines().map(str::to_string).collect(),
        None => {
            let installed = env("HOME").map(|h| PathBuf::from(h).join(".local").join("bin").join("spawnproof"));
            let program = installed.filter(|p| p.is_file()).map(|p| p.to_string_lossy().into_owned()).unwrap_or_else(|| "spawnproof".into());
            vec![program, "start".into()]
        }
    };
    let (program, args) = command.split_first().ok_or("no command to start Spawnproof with")?;
    let status = Command::new(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| format!("couldn't run {program}: {e} (is the spawnproof command installed? `spawnproof install` puts it in ~/.local/bin)"))?;
    if status.success() { Ok(()) } else { Err(format!("`spawnproof start` failed ({status}); see daemon.log in {}", state().display())) }
}

/// Serves a kept run's files to the window: shot://localhost/<run id>/<path in the run's folder>. Nothing outside the
/// runs folder the daemon named is served, whatever the address says.
fn serve_shot(app: &AppHandle, request: &Request<Vec<u8>>) -> Response<Cow<'static, [u8]>> {
    let reply = |code: StatusCode, kind: &str, body: Vec<u8>| {
        Response::builder().status(code).header("Content-Type", kind).body(Cow::Owned(body)).unwrap()
    };
    let not_found = || reply(StatusCode::NOT_FOUND, "text/plain", b"not found".to_vec());
    let Some(root) = app.state::<RunsFolder>().0.lock().unwrap().clone() else { return not_found() };
    let wanted = decode(request.uri().path().trim_start_matches('/'));
    let rel = Path::new(&wanted);
    if wanted.is_empty() || !rel.components().all(|c| matches!(c, Component::Normal(_))) {
        return not_found();
    }
    let (Ok(root), Ok(file)) = (root.canonicalize(), root.join(rel).canonicalize()) else { return not_found() };
    if !file.starts_with(&root) || !file.is_file() {
        return not_found();
    }
    let kind = match file.extension().and_then(|e| e.to_str()).map(str::to_ascii_lowercase).as_deref() {
        Some("png") => "image/png",
        Some("jpg") | Some("jpeg") => "image/jpeg",
        Some("gif") => "image/gif",
        Some("webp") => "image/webp",
        Some("txt") | Some("log") => "text/plain; charset=utf-8",
        Some("json") => "application/json",
        _ => "application/octet-stream",
    };
    match std::fs::read(&file) {
        Ok(bytes) => reply(StatusCode::OK, kind, bytes),
        Err(_) => not_found(),
    }
}

/// %20 and the like, back to what they stand for.
fn decode(path: &str) -> String {
    let bytes = path.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hex = |b: u8| (b as char).to_digit(16);
            if let (Some(high), Some(low)) = (hex(bytes[i + 1]), hex(bytes[i + 2])) {
                out.push((high * 16 + low) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn main() {
    // A start for the tray alone, as the login entry asks for (see settings): no window until it's asked for.
    let for_tray = std::env::args().skip(1).any(|arg| arg == "--tray");
    let listener = match instance::claim(!for_tray) {
        instance::Claim::Theirs => return,
        instance::Claim::Mine(listener) => listener,
    };
    let saved = settings::load();
    tauri::Builder::default()
        .manage(RunsFolder(Mutex::new(None)))
        .manage(Opening(Mutex::new(None)))
        .manage(TrayProblem(Mutex::new(None)))
        .manage(settings::Store(Mutex::new(saved)))
        .register_uri_scheme_protocol("shot", |ctx, request| serve_shot(ctx.app_handle(), &request))
        .invoke_handler(tauri::generate_handler![daemon, open_link, opening, app_settings, set_app_setting])
        .setup(move |app| {
            let app = app.handle().clone();
            if saved.tray {
                if let Err(problem) = tray::show(&app) {
                    eprintln!("spawnproof-dashboard: {problem}");
                    *app.state::<TrayProblem>().0.lock().unwrap() = Some(problem);
                }
            }
            if for_tray && !tray::showing(&app) {
                // Started for a tray that's off, or can't be shown: there's nothing to do, and no way to be quit.
                instance::release();
                std::process::exit(0);
            }
            if !for_tray {
                make_window(&app)?;
            }
            if let Some(listener) = listener {
                instance::listen(listener, app.clone());
            }
            follow(app);
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("the dashboard couldn't start")
        .run(|app, event| match event {
            // The last window closed. With the tray on the app stays, in the tray; without it, it's done.
            RunEvent::ExitRequested { code: None, api, .. } if tray::showing(app) => {
                api.prevent_exit();
                stays_in_the_tray(app);
            }
            RunEvent::Exit => instance::release(),
            // macOS: its Dock icon was clicked with the window closed.
            #[cfg(target_os = "macos")]
            RunEvent::Reopen { has_visible_windows: false, .. } => open_window(app, None),
            _ => {}
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The app is released with the rest of Spawnproof, as the same version. Cargo.toml has to say it again, since Cargo
    /// reads no other file for it: this fails when gradle.properties has moved on and Cargo.toml hasn't.
    #[test]
    fn the_apps_version_is_the_projects() {
        let properties = std::fs::read_to_string(concat!(env!("CARGO_MANIFEST_DIR"), "/../gradle.properties")).unwrap();
        let planned = properties.lines().find_map(|line| line.strip_prefix("version=")).expect("gradle.properties says the version");
        assert_eq!(
            env!("CARGO_PKG_VERSION"),
            planned.trim().trim_end_matches("-SNAPSHOT"),
            "dashboard/Cargo.toml and gradle.properties disagree: set `version` in dashboard/Cargo.toml, then run `cargo build` there so Cargo.lock follows"
        );
    }

    #[test]
    fn decodes_escaped_paths() {
        assert_eq!(decode("20261109-120000-000-abcd/screenshots/my%20test/front.png"), "20261109-120000-000-abcd/screenshots/my test/front.png");
        assert_eq!(decode("a%2"), "a%2");
        assert_eq!(decode("100%"), "100%");
    }

    #[test]
    fn the_window_asks_only_for_what_its_buttons_do() {
        assert!(allowed(&json!({"type": "status"})).is_ok());
        assert!(allowed(&json!({"type": "rerun", "id": "20261109-120000-000-abcd"})).is_ok());
        assert!(allowed(&json!({"type": "stop-game", "id": 12})).is_ok());
        assert!(allowed(&json!({"type": "set", "key": "slots", "value": "3"})).is_ok());
        assert!(allowed(&json!({"type": "set", "key": "display", "value": "xvfb"})).is_ok());
        // Not the daemon itself, nor where it reports to.
        assert!(allowed(&json!({"type": "stop", "force": true})).is_err());
        assert!(allowed(&json!({"type": "set", "key": "githubApi", "value": "https://example.com"})).is_err());
        assert!(allowed(&json!({"type": "acquire"})).is_err());
        assert!(allowed(&json!({})).is_err());
    }

    #[test]
    fn only_pull_requests_on_github_are_opened() {
        assert!(is_pull_request("https://github.com/GabePurc/spawnproof/pull/28"));
        assert!(is_pull_request("https://github.com/some-one/a.mod_2/pull/1"));
        assert!(!is_pull_request("http://github.com/GabePurc/spawnproof/pull/28"));
        assert!(!is_pull_request("https://github.com.example.com/GabePurc/spawnproof/pull/28"));
        assert!(!is_pull_request("https://github.com/GabePurc/spawnproof/pull/28/files"));
        assert!(!is_pull_request("https://github.com/GabePurc/spawnproof/pull/28?x=1"));
        assert!(!is_pull_request("https://github.com/GabePurc/../pull/28"));
        assert!(!is_pull_request("file:///etc/passwd"));
        assert!(!is_pull_request("https://github.com/GabePurc/spawnproof/pull/"));
    }
}
