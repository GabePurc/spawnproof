# Spawnproof

Test infrastructure for Minecraft mods, growing into a test framework: easy for someone testing by hand and for an AI agent,
fast, and able to guard pull requests. Open work is in the GitHub issues. The user sets the direction; Claude is the
developer.

- `src/`: the machine-wide queue and hidden display for test games (the daemon, the Gradle plugin and the `spawnproof`
  command). `run` splits tests across games and watches for hangs; `watch` tests watched repos' pull requests.
- `fabric/`: Spawnproof for Fabric, the test API and runner a mod's client game tests are written with. Its game API
  (`fabric/src/main/java/.../spawnproof/game`) is a port of Fabric API's client game test framework that came by way of
  Horsing Around. The `//?` comments in it are Stonecutter conditions for other loaders and versions, kept for #42.
- `dashboard/`: the dashboard app, in Tauri (Rust, with a plain HTML and JavaScript window in `ui/`). It's a client of the
  daemon's socket, like the command.

`README.md` says what each does for its users, and `fabric/README.md` covers the test API.

## How to decide

What counts, in order: the user's latest direction; what the code does when it's run; the docs and issues. Issues and docs
record what's wanted and why. The mechanisms and names they suggest are a starting point, and a better way is welcome.

- Make whatever change the work needs, anywhere in the project: code, tests, build, CI, docs and this file. Restructure,
  replace or delete what's in the way. There's no need to ask first.
- Something wrong, even outside the task? Fix it. A small fix goes in the same PR; a big one gets its own.
- Branch, commit, push and open pull requests without asking.
- Hit something stale here or in a README? Correct it in the same change, and cut what no longer earns its place.

Ask first only to:

- merge into `main`, publish a release, or change the repo's settings on GitHub;
- reverse something the user decided;
- break what a released version promised its users (the test API, the plugin's settings, the command, `results.json`)
  where an issue doesn't already call for it.

## Firm rules

- Nothing breaks without Spawnproof: a build whose daemon can't be reached, or one running on CI, runs its games directly
  as it always did.
- The plugin stays Java 17 bytecode, so it loads in any mod's Gradle.
- The ported files in `fabric/.../spawnproof/game` are Apache-2.0: keep their headers.

## Getting a change in

`main` takes only pull requests, squash-merged, with the `build` check passed and the branch up to date.

- Branch from a freshly fetched `origin/main`, not local main.
- A change needs no issue. Issues are for planned work and for things to come back to: open those assigned to the user
  (`--assignee GabePurc`), with the `claude` label when Claude works on one. A PR that finishes an issue says `Closes #<n>`.
- The PR's title and description become the commit on `main`. Say why the change was made as well as what it does, for
  someone reading the history.

## Build and test

While working, run only what the change touches. CI runs the whole build on every PR.

- `./gradlew build` builds both halves and runs the unit tests and the plugin's functional tests. The functional tests
  start real daemons and Gradle builds in temporary folders (`SPAWNPROOF_HOME`), apart from the machine's own queue.
  One class: `./gradlew :test --tests '*SchedulerTest'`.
- On Windows, until #50 is done, some of this fails with nothing wrong in your change. `TestRunFunctionalTest`,
  `WatchFunctionalTest`, `HangWatchTest` and `TestHistoryTest` have failing tests there, and so does `QueueFunctionalTest`,
  though only the one for a hung game. Use `./gradlew build --continue` and leave those to CI, which runs on Linux. The
  dashboard doesn't compile there: leave it to CI too.
- `./gradlew :fabric:runClientGameTest` runs Spawnproof for Fabric's self-test in a real game. CI runs no game, so run it
  here when the runtime changes. Results land in `fabric/build/run/clientGameTest/spawnproof/`.
  - `-Pspawnproof.tests=selftest-failing,plain` runs the tests that fail, throw and leave a world open on purpose.
  - `-Pspawnproof.tests=selftest-hanging` freezes the game on purpose: with `hangSeconds=20` in a trial home's
    `config/config.properties`, the hang watch stops it in half a minute and keeps what it was doing in `state/hangs/`.
  - `SKIPPED`, with a line from Spawnproof, means nothing has changed since it last passed. `-Pspawnproof.rerun` runs it
    anyway.
- `java -jar ../build/libs/spawnproof-<version>.jar test --games 2`, in `fabric/` after `./gradlew build`, runs that
  self-test across two games with this checkout's plugin. It queues on the machine's daemon, which then runs this build
  until another replaces it. Splitting tests across games is off on Windows (#50).
- `cargo test` and `cargo clippy --all-targets -- -D warnings` in `dashboard/` check the dashboard app, apart from Gradle.
  On Linux it needs `libwebkit2gtk-4.1-dev`, `libgtk-3-dev`, `librsvg2-dev` and `libxdo-dev`. Its window can be looked at
  in a browser by standing in for `window.__TAURI__` with sample data. Only CI compiles its macOS-only lines.
- The `Dashboard app` workflow packages the app for any PR that touches `dashboard/`, and keeps the files on its run.
- `./gradlew :fabric:publishToMavenLocal` puts Spawnproof for Fabric in Maven Local, for trying it in a mod's build.
- The Fabric half needs JDK 25, which Gradle finds or downloads.

## Releasing

Only when the user asks: Maven Central keeps every version for good.

- `version` in `gradle.properties` is the next release, as a snapshot. A release is a GitHub release on `main` tagged with
  that version (`v0.6.0` for `0.6.0-SNAPSHOT`), and `.github/workflows/release.yml` does the rest and says how. If one of
  its jobs fails, rerun only that job.
- After a release, the next PR moves `version` on to the next snapshot, and `version` in `dashboard/Cargo.toml` with it
  (without `-SNAPSHOT`), then `Cargo.lock`. The dashboard's tests fail while they disagree.
- `spawnproof install --dashboard` finds the app's files by name (`DashboardApp` in the command): a name changed there has
  to change in `dashboard-app.yml` too.
- To see what would go to Central without sending it: `SIGNING_KEY=... ./gradlew -Pversion=0.6.0 nmcpZipAggregation`, then
  look in `build/nmcp/zip/`.

## Style

- Plain English, in code comments and docs alike: comments are written for people reading the code, not as an API
  reference. Say what a thing is for and why, and leave out what the code already says.
- Messages people read (the console, `status`, reports) say what happened and what to do about it, without jargon.
