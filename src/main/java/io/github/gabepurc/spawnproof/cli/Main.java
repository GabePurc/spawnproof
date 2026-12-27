package io.github.gabepurc.spawnproof.cli;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.Git;
import io.github.gabepurc.spawnproof.Json;
import io.github.gabepurc.spawnproof.Version;
import io.github.gabepurc.spawnproof.client.Client;
import io.github.gabepurc.spawnproof.client.DaemonStarter;
import io.github.gabepurc.spawnproof.client.Text;
import io.github.gabepurc.spawnproof.daemon.DaemonConfig;
import io.github.gabepurc.spawnproof.Processes;
import io.github.gabepurc.spawnproof.watch.Checkout;
import io.github.gabepurc.spawnproof.watch.GitHub;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The spawnproof command. */
public final class Main {
	private static final String USAGE = """
		Usage: spawnproof <command>

		  status [--json]        What's running, waiting and playing, and the hidden display
		  pause | resume         Hold new games (running ones finish) / let them start again
		  slots <n>              How many test games run at once
		  display <mode>         auto (weston, else Xvfb; on Windows, a desktop of its own), weston, xvfb,
		                         or none (games show on your desktop)
		  config [<key> <value>] Show or change a setting (slots, display, resolution, holdWhilePlaying, ...)
		  run [options] -- <command...>
		                         Run any command as a queued game: it waits its turn and gets the hidden display
		      --exclusive          needs the machine to itself
		      --visible            show on the desktop instead
		      --play               you're playing: never waits, and holds test games back
		      --label <text>       shown in status (also SPAWNPROOF_LABEL)
		  test [<tests>] [options] [-- <gradle arguments>]
		                         In a mod's folder: run its client game tests across games, the longest first by past
		                         runs, with one set of results
		      --games <n>          how many games (default: the queue's game slots)
		      --only-failures      rerun only the tests that failed last time
		      --rerun              run them even if nothing has changed since they passed
		      --skip <tests>       tests to leave out
		      --clock ticks|real   one frame a tick, or normal speed (default: as fast as the games draw, six frames
		                           a tick)
		      --graphics normal    normal settings, for screenshots people will see
		      --task <task>        the game task (default: runClientGameTest)
		  watch [<test options>] In a mod's folder: test each new commit on its GitHub pull requests on this machine, with
		                         spawnproof test and these options, and put the result on the pull request as a check
		  unwatch [<owner/repo>] Stop watching (this folder's repo, or the one named)
		  pr <number>            Test a pull request of this folder's repo now: one from a fork, or one to run again
		  install [--init-script] [--service] [--dashboard]
		                         Put `spawnproof` in ~/.local/bin (on Windows, on your PATH too);
		                         --init-script also queues every Gradle build's games;
		                         --service starts the daemon when you log in (systemd), for watched repos; --dashboard
		                         fetches the dashboard app for this machine from this version's release
		  dashboard              Open the dashboard app: projects, live games, past results with screenshots
		  start                  Start the daemon if it isn't running (the first game starts it anyway)
		  stop [--force]         Stop the daemon (it starts again with the next game)
		  version
		""";

	private Main() {}

	public static void main(String[] args) {
		System.exit(run(args, System.out, System.err));
	}

	public static int run(String[] args, PrintStream out, PrintStream err) {
		String command = args.length == 0 ? "status" : args[0];
		List<String> rest = Arrays.asList(args).subList(Math.min(1, args.length), args.length);
		try {
			switch (command) {
				case "status":
					return status(rest, out);
				case "pause":
				case "resume":
					Client.call(Map.of("type", command), true);
					out.println(command.equals("pause") ? "Paused: running games finish, no new ones start until `spawnproof resume`." : "Resumed.");
					return 0;
				case "slots":
					return set("slots", one(rest, "slots <n>"), out);
				case "display":
					return set("display", one(rest, "display <auto|weston|xvfb|none>"), out);
				case "config":
					if (rest.isEmpty()) {
						for (Map.Entry<String, Object> e : Json.obj(Client.call(Map.of("type", "status"), true), "config").entrySet()) {
							out.println(e.getKey() + " = " + e.getValue());
						}
						out.println("(" + Dirs.configFile() + ")");
						return 0;
					}
					if (rest.size() != 2) throw new UsageException("config <key> <value>");
					return set(rest.get(0), rest.get(1), out);
				case "stop":
					try {
						Client.call(Map.of("type", "stop", "force", rest.contains("--force")), false);
						out.println("Stopped.");
					} catch (IOException e) {
						if (!Files.exists(Dirs.socket())) {
							out.println("Spawnproof isn't running.");
							return 0;
						}
						throw e;
					}
					return 0;
				case "run":
					return runCommand(rest, err);
				case "test":
					return test(rest, err);
				case "install":
					return install(rest, out);
				case "watch":
					return watch(rest, out, err);
				case "unwatch":
					return unwatch(rest, out);
				case "pr":
					return testPr(rest, out, err);
				case "dashboard":
					return dashboard(out);
				case "start": {
					// This version: an older one is replaced once its games are done, as a build would replace it.
					Map<String, Object> status = Client.callCurrent(Map.of("type", "status"), message -> err.println("spawnproof: " + message));
					out.println("Spawnproof " + Json.str(status, "version") + " is running (pid " + Json.num(status, "pid", -1) + ").");
					return 0;
				}
				case "version":
				case "--version":
					out.println(Version.VERSION);
					return 0;
				case "help":
				case "-h":
				case "--help":
					out.print(USAGE);
					return 0;
				default:
					throw new UsageException(null);
			}
		} catch (UsageException e) {
			if (e.getMessage() != null) err.println("Usage: spawnproof " + e.getMessage());
			else err.print(USAGE);
			return 2;
		} catch (IOException e) {
			err.println("spawnproof: " + e.getMessage());
			return 1;
		}
	}

	private static final class UsageException extends Exception {
		UsageException(String usage) {
			super(usage);
		}
	}

	private static String one(List<String> rest, String usage) throws UsageException {
		if (rest.size() != 1) throw new UsageException(usage);
		return rest.get(0);
	}

	private static int status(List<String> rest, PrintStream out) throws IOException {
		Map<String, Object> status;
		try {
			status = Client.call(Map.of("type", "status"), false);
		} catch (IOException e) {
			if (rest.contains("--json")) out.println("{\"type\":\"status\",\"running\":[],\"waiting\":[],\"playing\":[],\"daemon\":false}");
			else out.println("Spawnproof isn't running; it starts with the first game.");
			return 0;
		}
		out.println(rest.contains("--json") ? Json.write(status) : Text.status(status));
		return 0;
	}

	private static int set(String key, String value, PrintStream out) throws IOException {
		Client.call(Map.of("type", "set", "key", key, "value", value), true);
		out.println(key + " = " + value);
		return 0;
	}

	private static int runCommand(List<String> args, PrintStream err) throws IOException, UsageException {
		boolean exclusive = false;
		boolean visible = false;
		boolean play = false;
		String label = System.getenv("SPAWNPROOF_LABEL");
		int i = 0;
		for (; i < args.size(); i++) {
			String a = args.get(i);
			if (a.equals("--")) {
				i++;
				break;
			}
			if (!a.startsWith("--")) break;
			switch (a) {
				case "--exclusive" -> exclusive = true;
				case "--visible" -> visible = true;
				case "--play" -> play = true;
				case "--label" -> {
					if (++i >= args.size()) throw new UsageException("run --label <text> -- <command...>");
					label = args.get(i);
				}
				default -> throw new UsageException("run [--exclusive] [--visible] [--play] [--label <text>] -- <command...>");
			}
		}
		List<String> command = new ArrayList<>(args.subList(i, args.size()));
		if (command.isEmpty()) throw new UsageException("run [options] -- <command...>");
		if (System.getenv("SPAWNPROOF_LEASE") != null) {
			// Already inside a queued game (a run within a run): waiting again could wait on itself.
			return exec(command, null, null, null);
		}
		Path dir = Path.of("").toAbsolutePath();
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("project", dir.getFileName() == null ? dir.toString() : dir.getFileName().toString());
		String task = String.join(" ", command);
		request.put("task", task.length() > 80 ? task.substring(0, 77) + "..." : task);
		request.put("dir", dir.toString());
		request.put("branch", Git.branch(dir));
		request.put("label", label);
		request.put("role", play ? "play" : "test");
		request.put("exclusive", exclusive);
		request.put("hidden", !visible);
		request.put("pid", ProcessHandle.current().pid());
		// The dashboard's Stop: the command goes, and whatever it started with it.
		Stoppable child = new Stoppable();
		try (Client.Lease lease = Client.acquire(request, message -> err.println("spawnproof: " + message), reason -> {
			err.println("spawnproof: " + reason);
			child.stop();
		})) {
			if (lease.note != null && !visible && !play) err.println("spawnproof: " + lease.note);
			return exec(command, lease.display, Long.toString(lease.id), child);
		}
	}

	/** The command `spawnproof run` started, which may be asked to stop before it has. */
	private static final class Stoppable {
		private Process process;
		private boolean stopped;

		synchronized void started(Process p) {
			process = p;
			if (stopped) stop();
		}

		void stop() {
			Process p;
			synchronized (this) {
				stopped = true;
				p = process;
			}
			if (p != null) Processes.stop(p, 10);
		}
	}

	private static int exec(List<String> command, String display, String leaseId, Stoppable child) throws IOException {
		ProcessBuilder pb = new ProcessBuilder(command).inheritIO();
		Map<String, String> env = pb.environment();
		if (leaseId != null) env.put("SPAWNPROOF_LEASE", leaseId);
		if (display != null) {
			// A build with the plugin hides its games by this. On Windows that's all there is: the whole command could be put on
			// the hidden desktop, but so would a Gradle daemon it started, and every later build's windows with it.
			env.put("SPAWNPROOF_DISPLAY", display);
			if (!Dirs.isWindows()) {
				env.put("DISPLAY", display);
				env.remove("WAYLAND_DISPLAY");
				env.put("XDG_SESSION_TYPE", "x11");
			}
		}
		Process p = pb.start();
		if (child != null) child.started(p);
		try {
			return p.waitFor();
		} catch (InterruptedException e) {
			p.destroy();
			Thread.currentThread().interrupt();
			return 130;
		}
	}

	private static int install(List<String> args, PrintStream out) throws IOException {
		Path jar = DaemonStarter.classpath();
		if (Files.isDirectory(jar)) throw new IOException("install runs from Spawnproof's jar (java -jar spawnproof.jar install)");
		// Earlier copies: the command and the init script move to this one.
		try (var others = Files.list(jar.getParent())) {
			for (Path old : (Iterable<Path>) others::iterator) {
				String name = old.getFileName().toString();
				if (name.startsWith("spawnproof-") && name.endsWith(".jar") && !old.equals(jar)) {
					try {
						Files.deleteIfExists(old);
					} catch (FileSystemException inUse) {
						// Windows keeps a file that a running program has open (the daemon, a Gradle). The next install clears it away.
					}
				}
			}
		}
		if (Dirs.isWindows()) {
			Path bin = Path.of(System.getProperty("user.home"), ".local", "bin");
			WindowsInstall.writeCommand(bin, jar);
			out.println("Installed " + bin.resolve("spawnproof.cmd"));
			if (!WindowsInstall.onPath(bin, System.getenv("PATH"))) {
				try {
					WindowsInstall.addToPath(bin, WindowsInstall.ENVIRONMENT);
					out.println("(" + bin + " is on your PATH now. Terminals opened from here on find the command.)");
				} catch (IOException e) {
					out.println("(" + bin + " isn't on your PATH yet, and couldn't be added: " + e.getMessage() + ")");
				}
			}
		} else {
			Path bin = Path.of(System.getProperty("user.home"), ".local", "bin", "spawnproof");
			Files.createDirectories(bin.getParent());
			Files.writeString(bin, "#!/bin/sh\n# Written by `spawnproof install`.\nexec \"" + DaemonStarter.java() + "\" -cp \"" + jar
				+ "\" io.github.gabepurc.spawnproof.cli.Main \"$@\"\n");
			Files.setPosixFilePermissions(bin, PosixFilePermissions.fromString("rwxr-xr-x"));
			out.println("Installed " + bin);
			String path = System.getenv("PATH");
			if (path == null || !Arrays.asList(path.split(":")).contains(bin.getParent().toString())) {
				out.println("(" + bin.getParent() + " isn't on your PATH yet.)");
			}
		}
		if (args.contains("--service") || Files.isRegularFile(serviceFile())) installService(out);
		if (args.contains("--init-script")) {
			String gradleHome = System.getenv("GRADLE_USER_HOME");
			Path initScript = (gradleHome != null ? Path.of(gradleHome) : Path.of(System.getProperty("user.home"), ".gradle"))
				.resolve("init.d").resolve("spawnproof.gradle");
			Files.createDirectories(initScript.getParent());
			Files.writeString(initScript, initScript(jar, List.of(
				"// Written by `spawnproof install --init-script`: every Gradle build on this machine queues its Minecraft test games",
				"// through Spawnproof (https://github.com/GabePurc/spawnproof). Delete this file to stop.")));
			out.println("Installed " + initScript);
		}
		// The dashboard app, from this version's release: when it's asked for, and when an earlier install fetched one that
		// this version has now left behind, so the app and the daemon it talks to stay the same version.
		boolean asked = args.contains("--dashboard");
		String had = DashboardApp.fetchedVersion();
		if (asked || had != null && !had.equals(Version.VERSION) && DashboardApp.released(Version.VERSION)) {
			try {
				Path app = DashboardApp.fetch(Version.VERSION, out);
				out.println("Installed " + app + ": `spawnproof dashboard` opens it."
					+ (had != null ? " If the dashboard is open now, quit it and open it again to get this one." : ""));
			} catch (IOException e) {
				if (asked) throw e;
				out.println("The dashboard app is still Spawnproof " + had + "'s: " + e.getMessage() + ". `spawnproof install --dashboard` tries again.");
			}
		}
		return 0;
	}

	/** An init script that applies the plugin from this jar to a build (beside any copy it applies itself: the first wins). */
	static String initScript(Path jar, List<String> comment) {
		List<String> lines = new ArrayList<>(comment);
		lines.addAll(List.of(
			"initscript {",
			"\tdependencies {",
			"\t\tclasspath files('" + jar.toString().replace("\\", "\\\\").replace("'", "\\'") + "')",
			"\t}",
			"}",
			"beforeSettings { settings ->",
			"\tsettings.pluginManager.apply(io.github.gabepurc.spawnproof.gradle.SpawnproofPlugin)",
			"}",
			""));
		return String.join("\n", lines);
	}

	/** spawnproof test: the mod's game task through its Gradle wrapper, as a test run across games (see TestCommand). */
	private static int test(List<String> args, PrintStream err) throws IOException, UsageException {
		Path here = Path.of("").toAbsolutePath();
		List<String> command;
		try {
			command = TestCommand.build(here, args);
		} catch (TestCommand.BadOptions e) {
			throw new UsageException(e.getMessage());
		}
		err.println("spawnproof: " + String.join(" ", command));
		if (!TestCommand.applyPlugin(command)) {
			err.println("spawnproof: (running from classes, not a jar: the build uses its own copy of the plugin, if it has one)");
		}
		Process p = new ProcessBuilder(command).inheritIO().directory(here.toFile()).start();
		try {
			return p.waitFor();
		} catch (InterruptedException e) {
			p.destroy();
			Thread.currentThread().interrupt();
			return 130;
		}
	}

	/** This folder, as a checkout of a GitHub repo. */
	private static Checkout here() throws IOException {
		try {
			return Checkout.of(Path.of(""));
		} catch (IOException e) {
			if (String.valueOf(e.getMessage()).endsWith("isn't in a git checkout")) throw new IOException(e.getMessage() + ": run this in a mod's folder");
			throw e;
		}
	}

	/**
	 * spawnproof dashboard: opens the dashboard app, a program of its own (made with Tauri, in {@code dashboard/}), after
	 * starting the daemon it talks to. It's told where the daemon's socket is, so it finds the same one this command does.
	 */
	private static int dashboard(PrintStream out) throws IOException {
		Path app = dashboardApp();
		if (app == null) {
			out.println(DashboardApp.released(Version.VERSION)
				? "The dashboard app isn't installed. `spawnproof install --dashboard` fetches it for this machine, or download it from\n"
					+ "  " + DashboardApp.releasePage(Version.VERSION) + "\n"
					+ "(the AppImage or .deb on Linux, the .dmg on macOS). If it's somewhere other than the PATH, point SPAWNPROOF_DASHBOARD at it."
				: "The dashboard app isn't installed, and this is Spawnproof " + Version.VERSION + ", which hasn't been released, so there's none "
					+ "to fetch for it. Build it from the clone this jar came from: in dashboard/, run\n"
					+ "  cargo build --release\n"
					+ "then copy target/release/spawnproof-dashboard to ~/.local/bin (or point SPAWNPROOF_DASHBOARD at it).");
			return 1;
		}
		Client.callCurrent(Map.of("type", "status"), message -> out.println("spawnproof: " + message));
		return open(app, Dirs.state().resolve("dashboard.log"), out);
	}

	/** How long the app is watched after it's started: one that can't run stops well within this. */
	private static final long STARTS_WITHIN_MILLIS = 1500;

	/**
	 * Starts the app, with what it prints going to {@code log}, and says how that went. An app that stops at once with an
	 * error didn't start: an AppImage on a machine that can't mount it, say, or a build missing a library. What it said is
	 * shown here, since nobody would look for it in the log. One that stops at once without an error found a dashboard
	 * already running and had it open its window, so that's the dashboard opened too.
	 */
	static int open(Path app, Path log, PrintStream out) throws IOException {
		List<String> command = new ArrayList<>();
		// Its own session, as the daemon has: closing this terminal mustn't close the window. --wait is for when setsid has to
		// start the app as a child of its own: it then ends as the app does, so this still hears how that went.
		if (!Dirs.isWindows() && Files.isExecutable(Path.of("/usr/bin/setsid"))) command.addAll(List.of("/usr/bin/setsid", "--wait"));
		command.add(app.toString());
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("SPAWNPROOF_SOCKET", Dirs.socket().toString());
		// For starting the daemon again if it stops while the app is open: this command, from this jar.
		pb.environment().put("SPAWNPROOF_START", String.join("\n", startCommand()));
		Files.createDirectories(log.getParent());
		long logged = Files.exists(log) ? Files.size(log) : 0;
		pb.redirectErrorStream(true);
		pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
		pb.redirectInput(ProcessBuilder.Redirect.PIPE);
		Process started = pb.start();
		started.getOutputStream().close();
		boolean stopped;
		try {
			stopped = started.waitFor(STARTS_WITHIN_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			stopped = false;
		}
		if (!stopped || started.exitValue() == 0) {
			out.println("Opened the dashboard.");
			return 0;
		}
		out.println("The dashboard app didn't start: " + app + " stopped at once (exit code " + started.exitValue() + ").");
		List<String> said = saidSince(log, logged);
		if (!said.isEmpty()) {
			out.println("It said:");
			for (String line : said) out.println("  " + line);
			out.println("(All of it is in " + log + ".)");
		}
		if (said.stream().anyMatch(line -> line.contains("FUSE") || line.contains("fusermount"))) {
			out.println("An AppImage needs FUSE to run. Install it (on Ubuntu: sudo apt install fuse3), or use the release's .deb instead:\n  "
				+ DashboardApp.releasePage(Version.VERSION));
		}
		return 1;
	}

	/** The last few lines the app added to its log, from where the log ended before it started. */
	private static List<String> saidSince(Path log, long from) {
		try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(log.toFile(), "r")) {
			long length = file.length();
			long start = Math.max(Math.min(from, length), length - 20_000);
			file.seek(start);
			byte[] bytes = new byte[(int) (length - start)];
			file.readFully(bytes);
			List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
			return lines.subList(Math.max(0, lines.size() - 8), lines.size());
		} catch (IOException e) {
			return List.of();
		}
	}

	/** `spawnproof start` from this jar, with this java: the app runs it, one argument a line, to start the daemon. */
	private static List<String> startCommand() throws IOException {
		List<String> command = new ArrayList<>(List.of(DaemonStarter.java()));
		if (Dirs.override() != null) command.add("-Dspawnproof.home=" + Dirs.override());
		command.addAll(List.of("-cp", DaemonStarter.classpath().toString(), Main.class.getName(), "start"));
		return command;
	}

	/**
	 * SPAWNPROOF_DASHBOARD, or spawnproof-dashboard on the PATH, or where the app is installed (~/.local/bin, and on macOS the
	 * Applications folders); null if there's none.
	 */
	static Path dashboardApp() {
		String set = System.getenv("SPAWNPROOF_DASHBOARD");
		if (set != null && !set.isBlank()) return Files.isExecutable(Path.of(set)) ? Path.of(set) : null;
		String name = Dirs.isWindows() ? "spawnproof-dashboard.exe" : "spawnproof-dashboard";
		List<Path> places = new ArrayList<>();
		for (String dir : String.valueOf(System.getenv("PATH")).split(java.io.File.pathSeparator)) {
			if (!dir.isBlank()) places.add(Path.of(dir).resolve(name));
		}
		places.add(Path.of(System.getProperty("user.home"), ".local", "bin", name));
		places.addAll(DashboardApp.places());
		for (Path app : places) {
			if (Files.isRegularFile(app) && Files.isExecutable(app)) return app;
		}
		return null;
	}

	/** A request to the daemon that an older one wouldn't know. */
	private static Map<String, Object> callNew(Map<String, Object> request, PrintStream err) throws IOException {
		try {
			return Client.callCurrent(request, message -> err.println("spawnproof: " + message));
		} catch (IOException e) {
			if (String.valueOf(e.getMessage()).startsWith("unknown request")) {
				throw new IOException("the Spawnproof running now is older than this one and can't do that. It's replaced once its games are done: "
					+ "try again then");
			}
			throw e;
		}
	}

	/** spawnproof watch: the daemon tests each new commit on this repo's pull requests, as spawnproof test here would. */
	private static int watch(List<String> args, PrintStream out, PrintStream err) throws IOException, UsageException {
		try {
			TestCommand.check(args);
		} catch (TestCommand.BadOptions e) {
			throw new UsageException("watch [<tests>] [--games <n>] [--skip <tests>] [--clock real] [--graphics normal] [--task <task>] [-- <gradle arguments>]");
		}
		Checkout here = here();
		try {
			TestCommand.build(here.dir(), args);
		} catch (TestCommand.BadOptions e) {
			throw new UsageException(e.getMessage());
		}
		GitHub.checkCanReport(DaemonConfig.load(Dirs.configFile()).githubApi(), here.repo());
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("type", "watch");
		request.put("repo", here.repo());
		request.put("source", here.top().toString());
		request.put("path", here.path());
		request.put("args", args);
		Map<String, Object> reply = callNew(request, err);
		String test = "spawnproof test" + (args.isEmpty() ? "" : " " + String.join(" ", args)) + (here.path().isEmpty() ? "" : " in " + here.path());
		out.println("Watching " + here.repo() + ". Each new commit on its pull requests is tested on this machine (" + test + "), and the result "
			+ "goes on the pull request as the \"spawnproof\" check.");
		out.println("- To require it before merging: on GitHub, add \"spawnproof\" to the branch's required status checks.");
		out.println("- Pull requests from forks are tested only when you ask: spawnproof pr <number>.");
		out.println("- The tests run in a clone of its own: " + Json.str(reply, "dir"));
		if (!Dirs.isLinux()) {
			out.println("- Spawnproof stays running while it watches anything. After you've logged out or restarted, spawnproof start (or any "
				+ "build that uses it) gets it watching again.");
		} else if (!Files.isRegularFile(serviceFile())) {
			out.println("- Spawnproof stays running while it watches anything. To start it when you log in, too: spawnproof install --service");
		}
		return 0;
	}

	private static int unwatch(List<String> args, PrintStream out) throws IOException, UsageException {
		if (args.size() > 1) throw new UsageException("unwatch [<owner/repo>]");
		String repo = args.isEmpty() ? here().repo() : args.get(0);
		try {
			Client.call(Map.of("type", "unwatch", "repo", repo), false);
		} catch (IOException e) {
			if (!Files.exists(Dirs.socket())) throw new IOException("Spawnproof isn't running, so it isn't watching anything");
			throw e;
		}
		out.println("Stopped watching " + repo + ". Its clone is being deleted.");
		return 0;
	}

	private static int testPr(List<String> args, PrintStream out, PrintStream err) throws IOException, UsageException {
		if (args.size() != 1 || !args.get(0).replaceFirst("^#", "").matches("[1-9][0-9]*")) throw new UsageException("pr <number>");
		long number = Long.parseLong(args.get(0).replaceFirst("^#", ""));
		Map<String, Object> reply = callNew(Map.of("type", "test-pr", "repo", here().repo(), "pr", number), err);
		out.println(Json.str(reply, "message") + " spawnproof status shows how it goes.");
		return 0;
	}

	private static Path serviceFile() {
		String xdg = System.getenv("XDG_CONFIG_HOME");
		Path config = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".config");
		return config.resolve("systemd/user/spawnproof.service");
	}

	/**
	 * A systemd user service that starts the daemon when you log in, so watched repos are looked after without a build to
	 * start it. Installing again points it at the new jar. A daemon already running stays; the service's starts with the
	 * next login, or when that one stops.
	 */
	private static void installService(PrintStream out) throws IOException {
		if (!Dirs.isLinux()) throw new IOException("--service is for Linux (systemd) so far");
		Path systemctl = null;
		for (String dir : List.of("/usr/bin", "/bin", "/usr/local/bin")) if (Files.isExecutable(Path.of(dir, "systemctl"))) systemctl = Path.of(dir, "systemctl");
		if (systemctl == null) throw new IOException("--service needs systemd, and there's no systemctl here");
		Path unit = serviceFile();
		Files.createDirectories(unit.getParent());
		Files.createDirectories(Dirs.state());
		Files.writeString(unit, serviceUnit());
		systemctl(systemctl, "daemon-reload");
		systemctl(systemctl, "enable", "spawnproof.service");
		boolean running;
		try (Client.Connection ignored = Client.connect(false)) {
			running = true;
		} catch (IOException e) {
			running = false;
		}
		if (!running) systemctl(systemctl, "start", "spawnproof.service");
		out.println("Installed " + unit + ": Spawnproof starts when you log in" + (running ? " (the one running now carries on until then)." : ", and is running now."));
	}

	/** The service: the daemon as a build would start it, logging where it always does. */
	static String serviceUnit() throws IOException {
		List<String> command = new ArrayList<>();
		for (String part : DaemonStarter.daemonCommand()) command.add(part.matches("[\\w./:=+-]+") ? part : "\"" + part.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
		return String.join("\n",
			"# Written by `spawnproof install --service`. Stop it with: systemctl --user disable --now spawnproof",
			"[Unit]",
			"Description=Spawnproof: queues Minecraft test games, and tests the pull requests of watched repos",
			"Documentation=https://github.com/GabePurc/spawnproof",
			"",
			"[Service]",
			"ExecStart=" + String.join(" ", command),
			"WorkingDirectory=" + Dirs.state(),
			"StandardOutput=append:" + Dirs.daemonLog(),
			"StandardError=inherit",
			"Restart=on-failure",
			"RestartSec=10",
			"",
			"[Install]",
			"WantedBy=default.target",
			"");
	}

	private static void systemctl(Path systemctl, String... args) throws IOException {
		List<String> command = new ArrayList<>(List.of(systemctl.toString(), "--user"));
		command.addAll(List.of(args));
		Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
		p.getOutputStream().close();
		String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
		try {
			if (p.waitFor() != 0) throw new IOException("systemctl --user " + String.join(" ", args) + " failed" + (said.isEmpty() ? "" : ": " + said));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new java.io.InterruptedIOException("cancelled");
		}
	}
}
