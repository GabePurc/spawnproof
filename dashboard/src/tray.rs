// The dashboard in the system tray: an icon that says at a glance how the queue is doing, with a small menu to open the
// window or quit. With the tray on, closing the window leaves the app running here.
//
// The icon is the app's own, with a badge in its corner: a green dot while games run, an amber one while they only wait,
// pause bars while the queue is paused, a blue triangle while someone is playing, and the whole icon greyed while
// Spawnproof can't be reached. The menu's first line says the same in words, since Linux trays show no tooltip.

use serde_json::Value;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use tauri::image::Image;
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Manager, Wry};

const ID: &str = "spawnproof";

/// What the icon shows. When several are true the first of these wins: paused, playing, running, waiting.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Look {
    Idle,
    Running,
    Waiting,
    Paused,
    Playing,
    Offline,
}

/// The queue at a glance: the icon's look, and the same in words.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Glance {
    pub look: Look,
    pub line: String,
}

impl Glance {
    /// From the daemon's status.
    pub fn of(status: &Value) -> Glance {
        let count = |key: &str| status.get(key).and_then(Value::as_array).map_or(0, Vec::len);
        let (running, waiting, playing) = (count("running"), count("waiting"), count("playing"));
        let paused = status.get("paused").and_then(Value::as_bool).unwrap_or(false);
        let games = |n: usize| format!("{n} game{}", if n == 1 { "" } else { "s" });
        let mut line = match (running, waiting) {
            (0, 0) => "no games running".to_string(),
            (r, 0) => format!("{} running", games(r)),
            (0, w) => format!("{} waiting", games(w)),
            (r, w) => format!("{} running, {w} waiting", games(r)),
        };
        if playing > 0 {
            line.push_str(", someone is playing");
        }
        let line = if paused { format!("Paused: {line}") } else { capitalized(&line) };
        let look = if paused {
            Look::Paused
        } else if playing > 0 {
            Look::Playing
        } else if running > 0 {
            Look::Running
        } else if waiting > 0 {
            Look::Waiting
        } else {
            Look::Idle
        };
        Glance { look, line }
    }

    /// While the daemon can't be reached; `message` says why, as the window's banner does.
    pub fn offline(message: &str) -> Glance {
        let mut line: String = message.chars().take(90).collect();
        if line.len() < message.len() {
            line.push('…');
        }
        Glance { look: Look::Offline, line }
    }
}

fn capitalized(text: &str) -> String {
    let mut letters = text.chars();
    match letters.next() {
        Some(first) => first.to_uppercase().chain(letters).collect(),
        None => String::new(),
    }
}

/// The tray icon once it's made: kept so its picture and menu can follow the queue.
struct Tray {
    /// The menu's first line: the glance in words.
    line: MenuItem<Wry>,
    /// The app's icon, which each look is drawn on: RGBA, with its width and height.
    icon: (Vec<u8>, u32, u32),
    /// What it shows now, so it's only redrawn when that changes.
    shown: Mutex<Option<Glance>>,
    visible: AtomicBool,
}

/// Whether the icon is in the tray, as far as the app can tell: closing the window then leaves the app running.
pub fn showing(app: &AppHandle) -> bool {
    app.try_state::<Tray>().is_some_and(|tray| tray.visible.load(Ordering::Relaxed))
}

/// Puts the icon in the tray. Call it on the main thread. What comes back when it can't be done is for the Settings page.
pub fn show(app: &AppHandle) -> Result<(), String> {
    if let Some(tray) = app.try_state::<Tray>() {
        if let Some(icon) = app.tray_by_id(ID) {
            icon.set_visible(true).map_err(|e| format!("the tray icon couldn't be shown: {e}"))?;
        }
        tray.visible.store(true, Ordering::Relaxed);
        return Ok(());
    }
    // On Linux the tray library is looked for when the first icon is made, and not finding it is a panic. It's caught
    // here, so a machine without it still gets its dashboard, with the tray off.
    match catch_unwind(AssertUnwindSafe(|| make(app))) {
        Ok(Ok(tray)) => {
            app.manage(tray);
            Ok(())
        }
        Ok(Err(e)) => Err(format!("the tray icon couldn't be made: {e}")),
        Err(_) => Err("this machine has no tray library: install libayatana-appindicator3 (on Ubuntu: sudo apt install libayatana-appindicator3-1), then open the dashboard again".into()),
    }
}

/// Takes the icon out of the tray; the app then closes with its window.
pub fn hide(app: &AppHandle) {
    if let Some(tray) = app.try_state::<Tray>() {
        if let Some(icon) = app.tray_by_id(ID) {
            let _ = icon.set_visible(false);
        }
        tray.visible.store(false, Ordering::Relaxed);
    }
}

fn make(app: &AppHandle) -> tauri::Result<Tray> {
    let icon = Image::from_bytes(include_bytes!("../icons/128x128.png"))?;
    let (rgba, width, height) = (icon.rgba().to_vec(), icon.width(), icon.height());
    let line = MenuItem::with_id(app, "line", "Waiting for Spawnproof…", false, None::<&str>)?;
    let open = MenuItem::with_id(app, "open", "Open the dashboard", true, None::<&str>)?;
    // "Quit" alone could be read as stopping Spawnproof: games and the queue carry on without the dashboard.
    let quit = MenuItem::with_id(app, "quit", "Quit the dashboard", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&line, &PredefinedMenuItem::separator(app)?, &open, &PredefinedMenuItem::separator(app)?, &quit])?;
    TrayIconBuilder::with_id(ID)
        .icon(Image::new(&rgba, width, height))
        .tooltip("Spawnproof")
        .menu(&menu)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "open" => crate::open_window(app, None),
            "quit" => app.exit(0),
            _ => {}
        })
        .build(app)?;
    Ok(Tray { line, icon: (rgba, width, height), shown: Mutex::new(None), visible: AtomicBool::new(true) })
}

/// Shows the queue as it is now. Called every second from the thread that follows the daemon, it only touches the tray
/// when something changed.
pub fn update(app: &AppHandle, glance: Glance) {
    let Some(tray) = app.try_state::<Tray>() else { return };
    let mut shown = tray.shown.lock().unwrap();
    if shown.as_ref() == Some(&glance) {
        return;
    }
    let Some(icon) = app.tray_by_id(ID) else { return };
    if shown.as_ref().map(|g| g.look) != Some(glance.look) {
        let (rgba, width, height) = &tray.icon;
        let _ = icon.set_icon(Some(Image::new_owned(draw(rgba, *width, *height, glance.look), *width, *height)));
    }
    let _ = icon.set_tooltip(Some(format!("Spawnproof: {}", glance.line)));
    let _ = tray.line.set_text(&glance.line);
    *shown = Some(glance);
}

/// The icon for a look: `icon` (RGBA, `width` by `height`) with the look's badge in its bottom right corner, or greyed
/// and faded for offline.
pub fn draw(icon: &[u8], width: u32, height: u32, look: Look) -> Vec<u8> {
    let mut out = icon.to_vec();
    let disc: [f32; 3] = match look {
        Look::Idle => return out,
        Look::Offline => {
            for pixel in out.as_chunks_mut::<4>().0 {
                let grey = (0.30 * pixel[0] as f32 + 0.59 * pixel[1] as f32 + 0.11 * pixel[2] as f32) as u8;
                pixel[..3].fill(grey);
                pixel[3] = (pixel[3] as f32 * 0.55) as u8;
            }
            return out;
        }
        Look::Running => [52.0, 199.0, 89.0],
        Look::Waiting => [255.0, 176.0, 0.0],
        Look::Paused => [240.0, 240.0, 245.0],
        Look::Playing => [10.0, 132.0, 255.0],
    };
    const RIM: [f32; 3] = [22.0, 16.0, 32.0];
    const BARS: [f32; 3] = [40.0, 32.0, 56.0];
    const TRIANGLE: [f32; 3] = [255.0, 255.0, 255.0];
    let size = width.min(height) as f32;
    let (cx, cy, radius) = (width as f32 - size * 0.30, height as f32 - size * 0.30, size * 0.26);
    let rim = radius + size * 0.045;
    // The colour at a point, or none outside the badge. x and y are from the badge's middle, in radii.
    let at = |x: f32, y: f32| -> Option<[f32; 3]> {
        let far = (x * x + y * y).sqrt();
        if far > rim / radius {
            return None;
        }
        if far > 1.0 {
            return Some(RIM);
        }
        match look {
            Look::Paused if y.abs() <= 0.46 && (0.14..=0.44).contains(&x.abs()) => Some(BARS),
            // A triangle pointing right: its left edge is upright, and the other two meet at the point.
            Look::Playing if x >= -0.32 && y.abs() <= 0.52 * (0.56 - x) / 0.88 => Some(TRIANGLE),
            _ => Some(disc),
        }
    };
    // Each pixel is looked at in a 4 by 4 grid of points, so the badge's edges come out smooth.
    const GRID: u32 = 4;
    let first = |middle: f32| (middle - rim).floor().max(0.0) as u32;
    let last = |middle: f32, edge: u32| ((middle + rim).ceil() as u32).min(edge);
    for py in first(cy)..last(cy, height) {
        for px in first(cx)..last(cx, width) {
            let mut colour = [0.0f32; 3];
            let mut covered = 0.0f32;
            for sy in 0..GRID {
                for sx in 0..GRID {
                    let x = (px as f32 + (sx as f32 + 0.5) / GRID as f32 - cx) / radius;
                    let y = (py as f32 + (sy as f32 + 0.5) / GRID as f32 - cy) / radius;
                    if let Some(c) = at(x, y) {
                        for i in 0..3 {
                            colour[i] += c[i];
                        }
                        covered += 1.0;
                    }
                }
            }
            if covered == 0.0 {
                continue;
            }
            let alpha = covered / (GRID * GRID) as f32;
            let pixel = &mut out[((py * width + px) * 4) as usize..][..4];
            let under = pixel[3] as f32 / 255.0;
            let total = alpha + under * (1.0 - alpha);
            for i in 0..3 {
                let over = colour[i] / covered;
                pixel[i] = ((over * alpha + pixel[i] as f32 * under * (1.0 - alpha)) / total).round() as u8;
            }
            pixel[3] = (total * 255.0).round() as u8;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn the_glance_says_what_the_queue_is_doing() {
        let glance = |status: Value| Glance::of(&status);
        let quiet = glance(json!({"running": [], "waiting": [], "playing": [], "paused": false}));
        assert_eq!((quiet.look, quiet.line.as_str()), (Look::Idle, "No games running"));
        let one = glance(json!({"running": [{}], "waiting": [], "playing": []}));
        assert_eq!((one.look, one.line.as_str()), (Look::Running, "1 game running"));
        let busy = glance(json!({"running": [{}, {}], "waiting": [{}], "playing": []}));
        assert_eq!((busy.look, busy.line.as_str()), (Look::Running, "2 games running, 1 waiting"));
        let held = glance(json!({"running": [], "waiting": [{}, {}], "playing": []}));
        assert_eq!((held.look, held.line.as_str()), (Look::Waiting, "2 games waiting"));
        let playing = glance(json!({"running": [], "waiting": [{}], "playing": [{}]}));
        assert_eq!((playing.look, playing.line.as_str()), (Look::Playing, "1 game waiting, someone is playing"));
        // Paused shows over everything else: it stays until someone resumes.
        let paused = glance(json!({"running": [{}], "waiting": [{}], "playing": [{}], "paused": true}));
        assert_eq!((paused.look, paused.line.as_str()), (Look::Paused, "Paused: 1 game running, 1 waiting, someone is playing"));
        // A status with parts missing (an older Spawnproof's) still reads.
        assert_eq!(glance(json!({})).look, Look::Idle);
    }

    #[test]
    fn offline_keeps_its_line_short() {
        assert_eq!(Glance::offline("Spawnproof isn't running").line, "Spawnproof isn't running");
        let long = Glance::offline(&"x".repeat(200));
        assert_eq!(long.look, Look::Offline);
        assert_eq!(long.line.chars().count(), 91);
        assert!(long.line.ends_with('…'));
    }

    #[test]
    fn each_look_draws_its_own_icon() {
        let (width, height) = (64u32, 64u32);
        let icon: Vec<u8> = [120u8, 60, 200, 255].repeat((width * height) as usize);
        let pixel = |image: &[u8], x: u32, y: u32| -> [u8; 4] { image[((y * width + x) * 4) as usize..][..4].try_into().unwrap() };
        assert_eq!(draw(&icon, width, height, Look::Idle), icon);

        // The badge sits in the bottom right corner, and the rest of the icon is left alone.
        let running = draw(&icon, width, height, Look::Running);
        assert_eq!(pixel(&running, 45, 45), [52, 199, 89, 255]);
        assert_eq!(pixel(&running, 5, 5), [120, 60, 200, 255]);
        assert_eq!(pixel(&draw(&icon, width, height, Look::Waiting), 45, 45), [255, 176, 0, 255]);

        // Paused has two dark bars on a light disc, with the gap between them in the middle.
        let paused = draw(&icon, width, height, Look::Paused);
        assert_eq!(pixel(&paused, 45, 45), [240, 240, 245, 255]);
        assert_eq!(pixel(&paused, 40, 45), [40, 32, 56, 255]);
        assert_eq!(pixel(&paused, 50, 45), [40, 32, 56, 255]);

        // Playing has a white triangle on blue: white in the middle, blue above its point.
        let playing = draw(&icon, width, height, Look::Playing);
        assert_eq!(pixel(&playing, 45, 45), [255, 255, 255, 255]);
        assert_eq!(pixel(&playing, 52, 36), [10, 132, 255, 255]);

        // Offline is the whole icon, greyed and faded.
        let offline = draw(&icon, width, height, Look::Offline);
        let [r, g, b, a] = pixel(&offline, 5, 5);
        assert!(r == g && g == b && a < 255);

        // A badge on a see-through corner is still solid.
        let clear = vec![0u8; (width * height * 4) as usize];
        assert_eq!(pixel(&draw(&clear, width, height, Look::Running), 45, 45), [52, 199, 89, 255]);
    }
}
