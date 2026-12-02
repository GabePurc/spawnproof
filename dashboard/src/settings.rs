// The dashboard's own settings: whether it stays in the tray, whether it tells you when tests fail, and whether it
// starts when you log in. They're kept in dashboard.json beside Spawnproof's settings, and changed on the window's
// Settings page. The queue's settings (game slots, the hidden display) are the daemon's, not these.

use serde_json::{json, Value};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Settings {
    /// The icon in the tray, where the app stays when its window closes.
    pub tray: bool,
    /// A desktop notice when a test run or a watched pull request's tests fail.
    pub notices: bool,
    /// Whether the app has said, the first time its window closed, that it's still running in the tray.
    pub told_about_tray: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Settings { tray: true, notices: true, told_about_tray: false }
    }
}

/// The settings as they are now, for the app's threads.
pub struct Store(pub Mutex<Settings>);

fn file() -> PathBuf {
    crate::config().join("dashboard.json")
}

pub fn load() -> Settings {
    parse(&fs::read_to_string(file()).unwrap_or_default())
}

/// Whatever is missing or can't be read is as it would be on a first start.
fn parse(text: &str) -> Settings {
    let saved: Value = serde_json::from_str(text).unwrap_or(Value::Null);
    let usual = Settings::default();
    let flag = |key: &str, usual: bool| saved.get(key).and_then(Value::as_bool).unwrap_or(usual);
    Settings { tray: flag("tray", usual.tray), notices: flag("notices", usual.notices), told_about_tray: flag("toldAboutTray", usual.told_about_tray) }
}

pub fn save(settings: &Settings) -> Result<(), String> {
    let file = file();
    let text = json!({ "tray": settings.tray, "notices": settings.notices, "toldAboutTray": settings.told_about_tray });
    let write = || -> std::io::Result<()> {
        if let Some(folder) = file.parent() {
            fs::create_dir_all(folder)?;
        }
        fs::write(&file, format!("{text:#}\n"))
    };
    write().map_err(|e| format!("couldn't save the dashboard's settings in {}: {e}", file.display()))
}

// ---- Starting at login. The desktop is asked the way it asks to be: a file in its autostart folder on Linux, a launch
// agent on macOS. Whether the app starts at login is whether that file is there, so deleting it by hand turns it off too.

/// The file that has the desktop start the app, in the tray, when you log in.
pub fn login_entry() -> PathBuf {
    let home = PathBuf::from(crate::env("HOME").unwrap_or_else(|| ".".into()));
    if cfg!(target_os = "macos") {
        return home.join("Library").join("LaunchAgents").join("io.github.gabepurc.spawnproof.dashboard.plist");
    }
    crate::env("XDG_CONFIG_HOME").map(PathBuf::from).unwrap_or_else(|| home.join(".config")).join("autostart").join("spawnproof-dashboard.desktop")
}

pub fn starts_at_login() -> bool {
    login_entry().is_file()
}

pub fn start_at_login(on: bool) -> Result<(), String> {
    let entry = login_entry();
    if !on {
        return match fs::remove_file(&entry) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(format!("couldn't delete {}: {e}", entry.display())),
            _ => Ok(()),
        };
    }
    // An AppImage runs from a folder that's only there while it runs: the file to start is the AppImage itself.
    let program = match crate::env("APPIMAGE") {
        Some(appimage) => PathBuf::from(appimage),
        None => std::env::current_exe().map_err(|e| format!("couldn't tell where the dashboard app is: {e}"))?,
    };
    let text = if cfg!(target_os = "macos") { launch_agent(&program) } else { desktop_entry(&program) };
    let write = || -> std::io::Result<()> {
        if let Some(folder) = entry.parent() {
            fs::create_dir_all(folder)?;
        }
        fs::write(&entry, text)
    };
    write().map_err(|e| format!("couldn't write {}: {e}", entry.display()))
}

/// Linux: an autostart entry, which desktops read at login.
fn desktop_entry(program: &Path) -> String {
    // The program is quoted as the desktop entry format asks: its quotes' escapes first, then the backslashes those
    // added, since the whole line is a string, then % for the format's own codes.
    let mut quoted = String::new();
    for c in program.to_string_lossy().chars() {
        if matches!(c, '"' | '`' | '$' | '\\') {
            quoted.push('\\');
        }
        quoted.push(c);
    }
    let quoted = quoted.replace('\\', "\\\\").replace('%', "%%");
    format!(
        "[Desktop Entry]\n\
         # Written by Spawnproof's dashboard, for \"Start when I log in\" in its Settings. Turn that off there, or delete this file.\n\
         Type=Application\n\
         Name=Spawnproof\n\
         Comment=Spawnproof's dashboard, in the tray\n\
         Exec=\"{quoted}\" --tray\n\
         Terminal=false\n\
         X-GNOME-Autostart-enabled=true\n"
    )
}

/// macOS: a launch agent, which launchd runs at login.
fn launch_agent(program: &Path) -> String {
    let program = program.to_string_lossy().replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;");
    format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n\
         <!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n\
         <!-- Written by Spawnproof's dashboard, for \"Start when I log in\" in its Settings. Turn that off there, or delete this file. -->\n\
         <plist version=\"1.0\">\n\
         <dict>\n\
         \t<key>Label</key>\n\
         \t<string>io.github.gabepurc.spawnproof.dashboard</string>\n\
         \t<key>ProgramArguments</key>\n\
         \t<array>\n\
         \t\t<string>{program}</string>\n\
         \t\t<string>--tray</string>\n\
         \t</array>\n\
         \t<key>RunAtLoad</key>\n\
         \t<true/>\n\
         </dict>\n\
         </plist>\n"
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_missing_or_unreadable_are_the_usual_ones() {
        assert_eq!(parse(""), Settings::default());
        assert_eq!(parse("not json"), Settings::default());
        assert_eq!(parse(r#"{"tray": "yes"}"#), Settings::default());
        assert_eq!(parse(r#"{"tray": false}"#), Settings { tray: false, notices: true, told_about_tray: false });
        assert_eq!(parse(r#"{"notices": false, "toldAboutTray": true}"#), Settings { tray: true, notices: false, told_about_tray: true });
    }

    #[test]
    fn the_login_entry_starts_the_app_in_the_tray() {
        let entry = desktop_entry(Path::new("/home/someone/.local/bin/spawnproof-dashboard"));
        assert!(entry.starts_with("[Desktop Entry]\n"));
        assert!(entry.contains("\nExec=\"/home/someone/.local/bin/spawnproof-dashboard\" --tray\n"));
        // A folder with a space needs nothing more than the quotes; the characters the format reads are escaped.
        assert!(desktop_entry(Path::new("/opt/My Apps/dash")).contains("\nExec=\"/opt/My Apps/dash\" --tray\n"));
        assert!(desktop_entry(Path::new("/opt/100%/a$b")).contains("\nExec=\"/opt/100%%/a\\\\$b\" --tray\n"));

        let agent = launch_agent(Path::new("/Applications/Spawnproof.app/Contents/MacOS/spawnproof-dashboard"));
        assert!(agent.contains("<string>/Applications/Spawnproof.app/Contents/MacOS/spawnproof-dashboard</string>\n\t\t<string>--tray</string>"));
        assert!(launch_agent(Path::new("/Users/a&b/dash")).contains("<string>/Users/a&amp;b/dash</string>"));
    }
}
