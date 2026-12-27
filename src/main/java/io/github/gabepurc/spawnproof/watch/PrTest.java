package io.github.gabepurc.spawnproof.watch;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.Json;
import io.github.gabepurc.spawnproof.Processes;
import io.github.gabepurc.spawnproof.cli.TestCommand;
import io.github.gabepurc.spawnproof.run.MergedResults;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * One pull request's test: its commit checked out in the watched repo's own clone, kept in Spawnproof's state folder, and
 * `spawnproof test` run there with the options `spawnproof watch` was given. It's a build like any other, so its games wait
 * their turn in the queue.
 *
 * <p>The clone is kept between tests, build folders and all, so Gradle and Loom don't start from nothing each time; only
 * the files git tracks are put back as the commit has them.
 */
final class PrTest {
	/** A build that runs longer than this is stopped. */
	private static final long TIME_LIMIT_MS = 3 * 60 * 60_000L;
	/**
	 * How long Windows is given to let go of a file. One that's open can't be replaced there, and what a stopped build
	 * started takes a moment to go.
	 */
	static final long LET_GO_MS = Dirs.isWindows() ? 30_000 : 0;
	/** How many builds' consoles are kept. */
	private static final int LOGS_KEPT = 30;

	private final Path repoDir;
	private final Watch watch;
	final long pr;
	final String sha;
	private final String cloneUrl;
	private volatile Process process;
	private volatile String stoppedBecause;

	PrTest(Path repoDir, Watch watch, long pr, String sha, String cloneUrl) {
		this.repoDir = repoDir;
		this.watch = watch;
		this.pr = pr;
		this.sha = sha;
		this.cloneUrl = cloneUrl;
	}

	/** Why it was stopped before it finished, or null. */
	String stoppedBecause() {
		return stoppedBecause;
	}

	/** Stops it: the build's own way, then for good if it hasn't gone in half a minute. */
	void stop(String why) {
		stoppedBecause = why;
		Process p = process;
		if (p == null) return;
		p.descendants().forEach(ProcessHandle::destroy);
		p.destroy();
		Thread t = new Thread(() -> {
			try {
				if (!p.waitFor(30, TimeUnit.SECONDS)) {
					p.descendants().forEach(ProcessHandle::destroyForcibly);
					p.destroyForcibly();
				}
			} catch (InterruptedException ignored) {
				// The daemon is going.
			}
		}, "spawnproof-stop-pr");
		t.setDaemon(true);
		t.start();
	}

	/** Runs it. Null if the commit can't be had any more: the pull request moved on before its turn came. */
	Report.Outcome run() throws IOException, InterruptedException {
		Path checkout = repoDir.resolve("checkout");
		Path runs = repoDir.resolve("runs");
		Files.createDirectories(runs);
		Path log = runs.resolve("pr-" + pr + "-" + sha.substring(0, Math.min(7, sha.length())) + ".log");
		Files.deleteIfExists(log);
		pruneLogs(runs);
		Path resultsLog = runs.resolve("pr-" + pr + ".results");
		Files.deleteIfExists(resultsLog);
		long started = System.currentTimeMillis();
		say(log, "Spawnproof tests " + watch.repo() + " pull request #" + pr + " at " + sha);

		if (!Files.isDirectory(checkout.resolve(".git"))) {
			// Cloned beside its place and moved there whole: a clone that's killed halfway leaves something that looks like one.
			Path part = repoDir.resolve("checkout.part");
			MergedResults.deleteTree(part);
			MergedResults.deleteTree(checkout);
			if (git(log, repoDir, "clone", "--quiet", "--no-checkout", cloneUrl, part.getFileName().toString()) != 0) {
				return stopped() ? null : Report.error("Couldn't clone " + watch.repo() + " (see " + Report.tilde(log.toString()) + ")");
			}
			moveClone(part, checkout);
		}
		deleteLeftLocks(checkout.resolve(".git"));
		if (git(log, checkout, "fetch", "--quiet", "--force", "--no-tags", cloneUrl, "+refs/pull/" + pr + "/head:refs/spawnproof/pr/" + pr) != 0) {
			return stopped() ? null : Report.error("Couldn't fetch the pull request's commits (see " + Report.tilde(log.toString()) + ")");
		}
		if (git(log, checkout, "cat-file", "-e", sha + "^{commit}") != 0) return null;
		long giveUp = System.currentTimeMillis() + LET_GO_MS;
		while (git(log, checkout, "checkout", "--quiet", "--force", "--detach", sha) != 0 || git(log, checkout, "clean", "-ffdq") != 0) {
			if (stopped()) return null;
			if (System.currentTimeMillis() >= giveUp) return Report.error("Couldn't check out the commit (see " + Report.tilde(log.toString()) + ")");
			Thread.sleep(2000);
		}

		Path dir = checkout.resolve(watch.path()).normalize();
		if (!dir.startsWith(checkout) || !Files.isDirectory(dir)) return Report.error("The commit has no folder " + watch.path() + " to run the tests from");
		List<String> command;
		try {
			command = new ArrayList<>(TestCommand.build(dir, watch.args()));
			// A pull request's check is a run of its commit, every time: never the pass of a build that came to the same thing.
			command.add(TestCommand.RERUN);
		} catch (TestCommand.BadOptions e) {
			return Report.error("spawnproof watch's options don't work: " + e.getMessage());
		} catch (IOException e) {
			return Report.error("The commit has no Gradle wrapper (gradlew) to run the tests with");
		}
		TestCommand.applyPlugin(command);
		say(log, "$ " + String.join(" ", command));
		ProcessBuilder pb = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
			.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
		Map<String, String> env = pb.environment();
		env.put("SPAWNPROOF_LABEL", "PR #" + pr);
		env.put("SPAWNPROOF_RESULTS_LOG", resultsLog.toString());
		neverAsk(env);
		// The games are to queue, which a build that thinks it's on CI doesn't do.
		env.remove("CI");
		// Started at login, the daemon may have no JAVA_HOME for the wrapper to find a java with: it gets the daemon's.
		if (env.get("JAVA_HOME") == null) env.put("JAVA_HOME", System.getProperty("java.home"));
		int exit = runToEnd(pb);
		if (stopped()) return Report.error("Stopped: " + stoppedBecause);
		long duration = System.currentTimeMillis() - started;

		List<Map<String, Object>> results = new ArrayList<>();
		List<String> kept = new ArrayList<>();
		Path keep = repoDir.resolve("results").resolve("pr-" + pr);
		MergedResults.deleteTree(keep);
		Set<String> names = new HashSet<>();
		if (Files.isRegularFile(resultsLog)) {
			for (String line : Files.readAllLines(resultsLog, StandardCharsets.UTF_8)) {
				if (line.isBlank()) continue;
				try {
					Map<String, Object> entry = Json.parseObject(line);
					Path file = Path.of(Json.str(entry, "results"));
					results.add(Json.parseObject(Files.readString(file, StandardCharsets.UTF_8)));
					String name = String.valueOf(entry.get("task")).replaceAll("[^\\w.-]+", "-").replaceAll("^-+|-+$", "");
					if (name.isEmpty()) name = "results";
					while (!names.add(name)) name = name + "-again";
					Path copy = keep.resolve(name);
					copyResults(file.getParent(), copy);
					kept.add(copy.resolve("results.json").toString());
				} catch (IOException | RuntimeException e) {
					say(log, "Spawnproof couldn't read a test run's results: " + e);
				}
			}
		}
		return Report.of(exit, results, kept, Processes.tail(log, 3000), log.toString(), duration);
	}

	private boolean stopped() {
		return stoppedBecause != null;
	}

	private int git(Path log, Path dir, String... args) throws IOException, InterruptedException {
		if (stopped()) return 1;
		List<String> command = new ArrayList<>();
		// Tidying up is done before git returns, not left going in the background with its locks in the clone.
		command.addAll(List.of("git", "-c", "gc.autoDetach=false"));
		// Paths over 260 characters, which Windows has to be asked for: the clone's own place takes up a good part of that.
		if (Dirs.isWindows()) command.addAll(List.of("-c", "core.longpaths=true"));
		command.addAll(List.of(args));
		say(log, "$ " + String.join(" ", command));
		ProcessBuilder pb = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
			.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
		neverAsk(pb.environment());
		return runToEnd(pb);
	}

	/** Has git fail when it isn't signed in to where it's fetching from, rather than wait for an answer nobody's there to give. */
	private static void neverAsk(Map<String, String> env) {
		env.put("GIT_TERMINAL_PROMPT", "0");
		// Git for Windows asks in windows of its own, too.
		env.put("GCM_INTERACTIVE", "never");
		if (Dirs.isWindows()) env.put("GIT_ASKPASS", "");
	}

	/**
	 * Deletes the lock files of a git that was killed, which stop every git after it. (Stopping a process on Windows is
	 * always a kill, and a power cut is one anywhere.) No other git works in the clone, so nobody's using them.
	 */
	private static void deleteLeftLocks(Path gitDir) throws IOException {
		Path objects = gitDir.resolve("objects");
		List<Path> locks;
		try (Stream<Path> files = Files.find(gitDir, Integer.MAX_VALUE, (f, a) -> a.isRegularFile() && f.getFileName().toString().endsWith(".lock"))) {
			locks = files.filter(f -> !f.startsWith(objects)).toList();
		}
		for (Path lock : locks) Files.deleteIfExists(lock);
	}

	/** Moves the finished clone to its place. On Windows a virus scanner looking through it can hold that up for a moment. */
	private static void moveClone(Path from, Path to) throws IOException, InterruptedException {
		long giveUp = System.currentTimeMillis() + LET_GO_MS;
		while (true) {
			try {
				Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
				return;
			} catch (IOException e) {
				if (System.currentTimeMillis() >= giveUp) throw e;
				Thread.sleep(200);
			}
		}
	}

	private int runToEnd(ProcessBuilder pb) throws IOException, InterruptedException {
		pb.redirectInput(ProcessBuilder.Redirect.PIPE);
		Process p = pb.start();
		process = p;
		p.getOutputStream().close();
		try {
			if (stopped()) stop(stoppedBecause);
			if (!p.waitFor(TIME_LIMIT_MS, TimeUnit.MILLISECONDS)) {
				stop("it ran longer than " + TIME_LIMIT_MS / 3_600_000 + " hours");
				p.waitFor();
			}
			return p.exitValue();
		} catch (InterruptedException e) {
			stop("Spawnproof stopped");
			throw e;
		} finally {
			process = null;
		}
	}

	private static void say(Path log, String line) throws IOException {
		Files.writeString(log, "[spawnproof] " + line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
	}

	/** The results folder without the games' parts: results.json, report.txt, junit.xml and the screenshots. */
	private static void copyResults(Path from, Path to) throws IOException {
		try (Stream<Path> files = Files.walk(from)) {
			for (Path f : (Iterable<Path>) files::iterator) {
				Path rel = from.relativize(f);
				if (rel.startsWith("parts")) continue;
				Path target = to.resolve(rel.toString());
				if (Files.isDirectory(f)) Files.createDirectories(target);
				else Files.copy(f, target, StandardCopyOption.REPLACE_EXISTING);
			}
		}
	}

	private static void pruneLogs(Path runs) throws IOException {
		List<Path> logs;
		try (Stream<Path> files = Files.list(runs)) {
			logs = files.filter(f -> f.getFileName().toString().endsWith(".log")).sorted(Comparator.comparingLong(PrTest::modified).reversed()).toList();
		}
		for (int i = LOGS_KEPT - 1; i < logs.size(); i++) Files.deleteIfExists(logs.get(i));
	}

	private static long modified(Path f) {
		try {
			return Files.getLastModifiedTime(f).toMillis();
		} catch (IOException e) {
			return 0;
		}
	}
}
