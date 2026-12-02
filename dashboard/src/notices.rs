// Desktop notices when tests fail: a test run that ends with failures, or a watched pull request whose tests fail.
// Clicking one opens the dashboard on that run's results.
//
// The app follows the daemon's status whether or not its window is open, so this is where failures are noticed. A test
// run is known by its results being kept (a new folder among the kept runs), a pull request's result by its entry in the
// status changing. A pull request's test also keeps a run, in Spawnproof's own clone of the repo: that run gets no
// notice of its own, and is what the pull request's notice opens.

use notify_rust::{Notification, NotificationResponse};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::thread;
use tauri::AppHandle;

/// Runs that turn up together (after a while out of touch with the daemon, say) are looked at up to this many, the
/// newest ones.
const MOST_AT_ONCE: usize = 10;

pub struct Notice {
    pub title: String,
    pub body: String,
    /// The window's view to open when the notice is clicked: a run's results, or Live.
    pub open: Value,
}

/// What has been seen so far, so that each failure is told once, and nothing from before the app started is told at all.
#[derive(Default)]
pub struct Watching {
    /// False until the first look, which only takes note of how things stand.
    looked: bool,
    /// The newest kept run looked at. Runs' ids start with their time, so a later run's id sorts after it.
    seen: String,
    /// Each watched pull request's last result, by when it came: (repo, number) to the status's `at`.
    results: HashMap<(String, i64), i64>,
    /// What each watched repo is testing now, as "number sha": a change means a new test began.
    testing: HashMap<String, String>,
    /// The run kept by a repo's test under way, for its pull request's notice to open: repo to (run, project, failed).
    kept: HashMap<String, (String, String, bool)>,
}

impl Watching {
    /// Looks at the daemon's status and the kept runs' ids, and says what's worth a notice since the last look.
    /// `runs_folder` is where runs are kept, and `read` asks the daemon for a run's summary (its run.json).
    pub fn look(&mut self, status: &Value, runs_folder: &Path, run_ids: Vec<String>, read: &dyn Fn(&str) -> Option<Value>) -> Vec<Notice> {
        let mut notices = Vec::new();
        let repos = status.get("watching").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default();

        // A repo that began a new test: a run kept by its last one is no longer the one to open.
        for repo in repos {
            let name = text(repo, "repo");
            let now = repo.get("testing").filter(|t| t.is_object()).map(|t| format!("{} {}", number(t, "pr"), text(t, "sha")));
            match now {
                Some(now) if self.testing.get(&name) != Some(&now) => {
                    self.kept.remove(&name);
                    self.testing.insert(name, now);
                }
                Some(_) => {}
                None => {
                    self.testing.remove(&name);
                }
            }
        }

        // New runs.
        let mut new: Vec<String> = run_ids.into_iter().filter(|id| *id > self.seen).collect();
        new.sort();
        if let Some(newest) = new.last().cloned() {
            if self.looked {
                // Watched repos are cloned in watch/<owner>/<repo>/ beside the kept runs, as the daemon's Projects knows them.
                let clones = runs_folder.parent().map(|state| state.join("watch"));
                for id in new.iter().skip(new.len().saturating_sub(MOST_AT_ONCE)) {
                    let Some(run) = read(id) else { continue };
                    let failed = text(&run, "status") != "passed";
                    let project = text(&run, "project");
                    match clones.as_deref().and_then(|clones| watched_repo(&text(&run, "dir"), clones)) {
                        Some(repo) => {
                            // A build may keep several runs (one for each Minecraft version): a failed one is the one to open.
                            if failed || !self.kept.get(&repo).is_some_and(|(_, _, failed)| *failed) {
                                self.kept.insert(repo, (id.clone(), project, failed));
                            }
                        }
                        None if failed => notices.push(run_notice(id, &run)),
                        None => {}
                    }
                }
            }
            self.seen = newest;
        }

        // Pull requests' results.
        for repo in repos {
            let name = text(repo, "repo");
            for pr in repo.get("prs").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default() {
                let key = (name.clone(), number(pr, "pr"));
                let at = number(pr, "at");
                // One first seen later on (while out of touch, its test began and ended) is new if it has a result at all.
                let before = self.results.get(&key).copied().unwrap_or(if self.looked { 0 } else { at });
                self.results.insert(key, at.max(before));
                if at <= before {
                    continue;
                }
                let kept = self.kept.remove(&name);
                if matches!(text(pr, "state").as_str(), "failed" | "error") {
                    notices.push(Notice {
                        title: format!("{name} #{}: {}", number(pr, "pr"), or(text(pr, "summary"), "its tests failed")),
                        body: text(pr, "title"),
                        open: match kept {
                            Some((id, project, _)) => json!({ "name": "run", "id": id, "project": project }),
                            None => json!({ "name": "live" }),
                        },
                    });
                }
            }
        }
        self.looked = true;
        notices
    }
}

/// "horsing-around: 2 of 6 tests failed", and under it whose run it was and which tests.
fn run_notice(id: &str, run: &Value) -> Notice {
    let project = text(run, "project");
    let counts = run.get("counts").cloned().unwrap_or(Value::Null);
    let (tests, passed) = (number(&counts, "tests"), number(&counts, "passed"));
    let summary = if tests > passed {
        format!("{} of {tests} test{} failed", tests - passed, if tests == 1 { "" } else { "s" })
    } else {
        "the test run went wrong".to_string()
    };
    let place = or(text(run, "label"), &text(run, "branch"));
    let mut body = text(run, "task");
    if !place.is_empty() {
        body.push_str(&format!(" ({place})"));
    }
    let names: Vec<String> = run.get("notPassed").and_then(Value::as_array).map(|names| names.iter().filter_map(Value::as_str).map(str::to_string).collect()).unwrap_or_default();
    if !names.is_empty() {
        body.push('\n');
        body.push_str(&names.iter().take(3).cloned().collect::<Vec<_>>().join(", "));
        if names.len() > 3 {
            body.push_str(&format!(" and {} more", names.len() - 3));
        }
    }
    Notice { title: format!("{project}: {summary}"), body, open: json!({ "name": "run", "id": id, "project": project }) }
}

fn text(of: &Value, key: &str) -> String {
    of.get(key).and_then(Value::as_str).unwrap_or_default().to_string()
}

fn number(of: &Value, key: &str) -> i64 {
    of.get(key).and_then(|n| n.as_i64().or_else(|| n.as_f64().map(|f| f as i64))).unwrap_or(0)
}

fn or(text: String, otherwise: &str) -> String {
    if text.is_empty() { otherwise.to_string() } else { text }
}

/// "owner/repo" for a folder in Spawnproof's clone of a watched repo (`<clones>/<owner>/<repo>/...`).
fn watched_repo(dir: &str, clones: &Path) -> Option<String> {
    let inside = Path::new(dir).strip_prefix(clones).ok()?;
    let mut parts = inside.components().map(|part| part.as_os_str().to_string_lossy().into_owned());
    Some(format!("{}/{}", parts.next()?, parts.next()?))
}

/// The kept runs there are now: the folders in `runs_folder` named as runs are (20261109-120000-000-abcd). A run is moved
/// into place whole, so one that's listed is ready to read.
pub fn run_ids(runs_folder: &Path) -> Vec<String> {
    let Ok(folders) = std::fs::read_dir(runs_folder) else { return Vec::new() };
    folders.flatten().filter_map(|folder| folder.file_name().into_string().ok()).filter(|name| is_run_id(name)).collect()
}

fn is_run_id(name: &str) -> bool {
    let shape = "dddddddd-dddddd-ddd-xxxx";
    name.len() == shape.len()
        && name.chars().zip(shape.chars()).all(|(c, s)| match s {
            'd' => c.is_ascii_digit(),
            'x' => c.is_ascii_digit() || ('a'..='f').contains(&c),
            _ => c == s,
        })
}

/// Shows a notice on the desktop, and opens the window on what it's about if it's clicked. It waits for that on a thread
/// of its own, for as long as the notice is up.
pub fn tell(app: &AppHandle, notice: Notice) {
    let app = app.clone();
    thread::spawn(move || {
        #[cfg(target_os = "macos")]
        {
            // Whose notice it is: without this, macOS shows it as another app's. Once is enough, and all it takes.
            static NAMED: std::sync::Once = std::sync::Once::new();
            NAMED.call_once(|| {
                let _ = notify_rust::set_application(&app.config().identifier);
            });
        }
        let mut desktop = Notification::new();
        // "default" is what a click on the notice itself does; where a desktop shows it as a button, it reads "Open".
        desktop.appname("Spawnproof").summary(&notice.title).body(&notice.body).action("default", "Open");
        if let Some(icon) = icon() {
            desktop.icon(icon);
        }
        match desktop.show() {
            Ok(shown) => {
                let _ = shown.wait_for_response(move |response: &NotificationResponse| {
                    if matches!(response, NotificationResponse::Default | NotificationResponse::Action(_)) {
                        crate::open_window(&app, Some(notice.open));
                    }
                });
            }
            Err(e) => eprintln!("spawnproof-dashboard: couldn't show a desktop notice ({e}). It was: {}: {}", notice.title, notice.body),
        }
    });
}

/// The app's icon as a file, which is how Linux desktops take a notice's icon. macOS shows the app's own.
fn icon() -> Option<&'static str> {
    static FILE: OnceLock<Option<String>> = OnceLock::new();
    FILE.get_or_init(|| {
        if !cfg!(target_os = "linux") {
            return None;
        }
        let file: PathBuf = crate::socket().with_file_name("dashboard-icon.png");
        std::fs::write(&file, include_bytes!("../icons/128x128.png")).ok()?;
        Some(file.to_string_lossy().into_owned())
    })
    .as_deref()
}

#[cfg(test)]
mod tests {
    use super::*;

    const RUNS: &str = "/state/runs";

    fn run(project: &str, dir: &str, status: &str, not_passed: &[&str]) -> Value {
        json!({
            "project": project, "task": ":runClientGameTest", "dir": dir, "branch": "main", "label": null, "status": status,
            "counts": { "tests": 6, "passed": 6 - not_passed.len() }, "notPassed": not_passed,
        })
    }

    /// One look, with the runs there are: (id, run).
    fn look(watching: &mut Watching, status: Value, runs: &[(&str, Value)]) -> Vec<Notice> {
        let ids = runs.iter().map(|(id, _)| id.to_string()).collect();
        watching.look(&status, Path::new(RUNS), ids, &|id| runs.iter().find(|(known, _)| *known == id).map(|(_, run)| run.clone()))
    }

    #[test]
    fn a_failed_run_is_told_once_and_old_ones_never() {
        let mut watching = Watching::default();
        let runs = [
            ("20261201-100000-000-aaaa", run("horses", "/code/horses", "failed", &["ride"])),
            ("20261201-110000-000-bbbb", run("horses", "/code/horses", "passed", &[])),
            ("20261201-120000-000-cccc", run("horses", "/code/horses", "failed", &["ride", "feed", "jump", "swim"])),
        ];
        // What was there when the app started is history.
        assert!(look(&mut watching, json!({}), &runs[..1]).is_empty());
        assert!(look(&mut watching, json!({}), &runs[..2]).is_empty());
        let told = look(&mut watching, json!({}), &runs);
        assert_eq!(told.len(), 1);
        assert_eq!(told[0].title, "horses: 4 of 6 tests failed");
        assert_eq!(told[0].body, ":runClientGameTest (main)\nride, feed, jump and 1 more");
        assert_eq!(told[0].open, json!({ "name": "run", "id": "20261201-120000-000-cccc", "project": "horses" }));

        // The same runs a second later: nothing new.
        assert!(look(&mut watching, json!({}), &runs).is_empty());
    }

    #[test]
    fn a_run_that_went_wrong_without_a_failed_test_says_so() {
        let mut watching = Watching::default();
        look(&mut watching, json!({}), &[]);
        let told = look(&mut watching, json!({}), &[("20261201-120000-000-cccc", run("horses", "/code/horses", "failed", &[]))]);
        assert_eq!(told[0].title, "horses: the test run went wrong");
        assert_eq!(told[0].body, ":runClientGameTest (main)");
    }

    fn watching_status(testing: Value, state: &str, at: i64, summary: &str) -> Value {
        json!({ "watching": [{
            "repo": "someone/horses", "testing": testing,
            "prs": [{ "pr": 12, "sha": "abc1234", "state": state, "title": "Longer manes", "summary": summary, "at": at }],
        }] })
    }

    #[test]
    fn a_pull_request_that_fails_is_told_once_and_opens_its_run() {
        let mut watching = Watching::default();
        let testing = json!({ "pr": 12, "sha": "abc1234" });
        // An earlier result, from before the app started.
        assert!(look(&mut watching, watching_status(Value::Null, "failed", 1000, "1 of 6 tests failed"), &[]).is_empty());
        assert!(look(&mut watching, watching_status(testing.clone(), "testing", 1000, ""), &[]).is_empty());

        // Its run is kept while it's still being tested: no notice yet, since the pull request's own is coming.
        let kept = [("20261201-120000-000-cccc", run("horses", "/state/watch/someone/horses/checkout", "failed", &["ride"]))];
        assert!(look(&mut watching, watching_status(testing, "testing", 1000, ""), &kept).is_empty());

        let told = look(&mut watching, watching_status(Value::Null, "failed", 2000, "1 of 6 tests failed"), &kept);
        assert_eq!(told.len(), 1);
        assert_eq!(told[0].title, "someone/horses #12: 1 of 6 tests failed");
        assert_eq!(told[0].body, "Longer manes");
        assert_eq!(told[0].open, json!({ "name": "run", "id": "20261201-120000-000-cccc", "project": "horses" }));
        assert!(look(&mut watching, watching_status(Value::Null, "failed", 2000, "1 of 6 tests failed"), &kept).is_empty());
    }

    #[test]
    fn a_pull_request_whose_build_broke_opens_live_and_one_that_passes_is_quiet() {
        let mut watching = Watching::default();
        look(&mut watching, watching_status(Value::Null, "waiting", 0, ""), &[]);
        let told = look(&mut watching, watching_status(Value::Null, "failed", 2000, "The build failed before the tests ran"), &[]);
        assert_eq!(told[0].title, "someone/horses #12: The build failed before the tests ran");
        assert_eq!(told[0].open, json!({ "name": "live" }));

        assert!(look(&mut watching, watching_status(Value::Null, "passed", 3000, "All 6 tests passed"), &[]).is_empty());
        // Stopped from the dashboard: its state changes, but there's no new result to tell.
        assert!(look(&mut watching, watching_status(Value::Null, "error", 3000, "Not finished: stopped from the dashboard"), &[]).is_empty());
    }

    #[test]
    fn a_run_left_by_an_earlier_test_isnt_the_next_ones() {
        let mut watching = Watching::default();
        look(&mut watching, watching_status(json!({ "pr": 12, "sha": "abc1234" }), "testing", 0, ""), &[]);
        // That commit's run was kept, but a newer commit replaced it before its result came.
        let kept = [("20261201-120000-000-cccc", run("horses", "/state/watch/someone/horses/checkout", "failed", &["ride"]))];
        look(&mut watching, watching_status(json!({ "pr": 12, "sha": "abc1234" }), "testing", 0, ""), &kept);
        look(&mut watching, watching_status(json!({ "pr": 12, "sha": "def5678" }), "testing", 0, ""), &kept);
        let told = look(&mut watching, watching_status(Value::Null, "failed", 2000, "The build failed before the tests ran"), &kept);
        assert_eq!(told[0].open, json!({ "name": "live" }));
    }

    #[test]
    fn runs_are_told_from_other_folders_by_their_names() {
        assert!(is_run_id("20261109-120000-000-abcd"));
        assert!(!is_run_id(".keeping-12345"));
        assert!(!is_run_id("20261109-120000-000-abcg"));
        assert!(!is_run_id("20261109-120000-000-abcd-more"));
        assert_eq!(watched_repo("/state/watch/someone/horses/checkout/mod", Path::new("/state/watch")).as_deref(), Some("someone/horses"));
        assert_eq!(watched_repo("/code/horses", Path::new("/state/watch")), None);
        assert_eq!(watched_repo("/state/watch/someone", Path::new("/state/watch")), None);
    }
}
