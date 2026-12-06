# Spawnproof

Test infrastructure for Minecraft mods, growing into a test framework (roadmap: #5). Today it has:

- a machine-wide queue and hidden display for test games: the daemon, the Gradle plugin and the `spawnproof` command, in
  `src/`, with the daemon's testing of watched repos' pull requests in its `watch` package;
- Spawnproof for Fabric, the test API and runner a mod's client game tests are written with, in `fabric/`. The game API
  tests reach through it (`fabric/src/main/java/.../spawnproof/game`) is a port of Fabric API's client game test framework
  that came by way of Horsing Around. Its files are Apache-2.0: keep their headers. The `//?` comments in them are
  Stonecutter conditions for other loaders and versions, kept for the later steps of #42.
- the dashboard app, in `dashboard/`: a Tauri app (Rust, with a plain HTML and JavaScript window in `ui/`) that's a client
  of the daemon's socket, like the command. It stays in the system tray when its window closes, and puts a notice on the
  desktop when tests fail.

The README says what each does for its users. `fabric/README.md` covers the test API.

## Firm rules

- Every change, however small, starts from a GitHub issue. Reuse one that fits, or open one assigned to the user
  (`--assignee GabePurc`) with the `claude` label when Claude works on it. Claude can't be assigned on GitHub, so the label
  stands in.
- Branch as `<n>-<slug>` from a freshly fetched `origin/main`, not local main. Bring the branch up to date with `main`
  before asking for a merge.
- The PR says `Closes #<n>`; the `linked-issue` check fails a PR into `main` without it. One issue per PR.
- PRs are squash-merged, so the PR's title and description become the commit on `main`: write them for someone reading
  the history.
- Nothing breaks without Spawnproof: a build whose daemon can't be reached, or one running on CI, runs its games directly
  as it always did.

## Build and test

- `./gradlew build` builds both halves and runs the unit tests and the plugin's functional tests. The functional tests
  start real daemons and Gradle builds in temporary folders (`SPAWNPROOF_HOME`), apart from the machine's own queue.
- `./gradlew :fabric:runClientGameTest` runs Spawnproof for Fabric's self-test in a real game.
  `-Pspawnproof.tests=selftest-failing,plain` runs the tests that fail, throw and leave a world open on purpose,
  and `-Pspawnproof.tests=selftest-hanging` one that freezes the game on purpose: with `hangSeconds=20` in a trial
  home's `config/config.properties`, the hang watch stops it in half a minute and keeps what it was doing in
  `state/hangs/`.
  Results land in `fabric/build/run/clientGameTest/spawnproof/`.
- With a plugin that has it (0.5.0 on), a test game that's exactly what last passed is skipped, this repo's self-test
  included: `> Task :fabric:runClientGameTest SKIPPED` with a line from Spawnproof saying so isn't a fault. Add
  `-Pspawnproof.rerun` (or `--rerun` to `spawnproof test`) when the point is to see the game run.
- `java -jar ../build/libs/spawnproof-0.6.0-SNAPSHOT.jar test --games 2`, in `fabric/` after `./gradlew build`, runs that
  self-test as a test run across two games with this checkout's plugin. It queues on the machine's daemon, which then
  runs this build until another build replaces it.
- `cargo build` in `dashboard/` builds the dashboard app, apart from Gradle; `cargo test` and `cargo clippy` check it, as CI
  does. On Linux it needs `libwebkit2gtk-4.1-dev`, `libgtk-3-dev`, `librsvg2-dev` and `libxdo-dev`. Its window can be looked
  at in a browser by standing in for `window.__TAURI__` with sample data. Its tray icon needs `libayatana-appindicator3-1`
  when it runs, not to build. CI also builds it on macOS, which is the only place its macOS-only lines get compiled.
- `cargo tauri build --bundles deb,appimage` in `dashboard/` packages the app as a release does (it needs
  `cargo install tauri-cli`, and on Linux `libayatana-appindicator3-dev` to put in the AppImage). The `Dashboard app`
  workflow does that on Linux and macOS for any PR that touches `dashboard/`, and keeps the files on its run.
- `./gradlew :fabric:publishToMavenLocal` puts Spawnproof for Fabric in Maven Local, for trying it in a mod's build.
- The Fabric half needs JDK 25 (Minecraft 26.x); the plugin is compiled for Java 17, so it loads in any mod's Gradle.

## Releasing

- `version` in `gradle.properties` is the next release, as a snapshot (`0.6.0-SNAPSHOT`).
- A release is a GitHub release on `main` tagged `v0.6.0`, made only when the user asks: Maven Central keeps every version
  for good. `.github/workflows/release.yml` checks the tag against `gradle.properties`, then puts each loader's library on
  Maven Central (`spawnproof-fabric` so far), the plugin on the Gradle Plugin Portal, and on the release the jar and the
  dashboard app (`dashboard-app.yml` builds it: an AppImage and a `.deb` for Linux, a `.dmg` and the packed app for
  macOS). If one of those jobs fails, rerun only that job.
- The dashboard app's files are named for `spawnproof install --dashboard` to find (`DashboardApp` in the command): a
  name changed in one place has to change in the other. The macOS app is signed ad hoc, with no Apple developer account
  behind it.
- After a release, the next change's PR moves `version` on to the next snapshot, and `version` in `dashboard/Cargo.toml` with
  it (without `-SNAPSHOT`; then `cargo build` there, so `Cargo.lock` follows). The dashboard's tests fail while the two
  disagree.
- The workflow's secrets:
  - `CENTRAL_USERNAME` and `CENTRAL_PASSWORD`, a Central Portal user token;
  - `SIGNING_KEY`, an armored private key whose public half is on keyserver.ubuntu.com, and `SIGNING_PASSWORD`;
  - `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET`, from the Plugin Portal.
- To see what would go to Central without sending it: `SIGNING_KEY=... ./gradlew -Pversion=0.6.0 nmcpZipAggregation`, then
  look in `build/nmcp/zip/`.

## Style

- Plain English, in code comments and docs alike: comments are written for people reading the code, not as an API
  reference. Say what a thing is for and why, and leave out what the code already says.
- Messages people read (the console, `status`, reports) say what happened and what to do about it, without jargon.
