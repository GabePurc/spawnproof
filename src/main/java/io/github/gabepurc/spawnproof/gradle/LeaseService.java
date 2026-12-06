package io.github.gabepurc.spawnproof.gradle;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.client.Client;
import io.github.gabepurc.spawnproof.daemon.DaemonConfig;
import io.github.gabepurc.spawnproof.run.HangWatch;
import io.github.gabepurc.spawnproof.run.Hangs;
import io.github.gabepurc.spawnproof.run.KeptRuns;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import io.github.gabepurc.spawnproof.client.Text;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.logging.StandardOutputListener;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.tooling.events.FinishEvent;
import org.gradle.tooling.events.OperationCompletionListener;
import org.gradle.tooling.events.task.TaskFinishEvent;
import org.gradle.tooling.events.task.TaskOperationResult;
import org.gradle.tooling.events.task.TaskSkippedResult;
import org.gradle.tooling.events.task.TaskSuccessResult;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Holds this build's game slots. A slot is let go when its task finishes, passes or fails; whatever is left goes when the
 * build ends, and if the whole Gradle process dies, the daemon notices the connection close.
 */
public abstract class LeaseService implements BuildService<BuildServiceParameters.None>, OperationCompletionListener, AutoCloseable {
	private final Map<String, Client.Lease> leases = new ConcurrentHashMap<>();
	private final Map<String, Keep> toKeep = new ConcurrentHashMap<>();

	/**
	 * A test game's results, to keep once its task is done if the game wrote any: where they are, which is only asked once
	 * the game has run, and whose they are.
	 */
	private record Keep(Supplier<Path> results, Map<String, Object> who, long startedAt) {}
	private final TimeLimit timeLimit = new TimeLimit();
	private final Map<String, Watched> watched = new ConcurrentHashMap<>();
	private final Fingerprint.Hashes hashes = new Fingerprint.Hashes();
	private final Map<String, Trying> trying = new ConcurrentHashMap<>();
	private final AtomicInteger notRun = new AtomicInteger();
	private final AtomicLong notRunTookMs = new AtomicLong();

	/**
	 * A test game that's running, or about to: what it's made of (Fingerprint), to write down as its last pass if it
	 * passes; null for a run that leaves no pass, whichever way it goes. {@code runFolder} says where it runs, and isn't asked until it has: a task may only learn that as it runs.
	 * {@code madeOf} works out what it's made of afresh, and {@code inputsAfter} is what that came to once it had run.
	 * {@code before} is how {@code beforeFolder},
	 * where it ran last time, stood as this run began; both null on a first run.
	 */
	private record Trying(String inputs, Supplier<String> madeOf, String inputsAfter, String rootDir, String projectDir, long startedAt,
		Supplier<Path> runFolder, String beforeFolder, String before) {}

	/** A game being watched for signs of life, and what has to be undone when its task is done. */
	private record Watched(HangWatch watch, Task task, Console console) {}

	/** What a task's game prints: how much, since writing is a sign of life, and the end of it, to keep if the game hangs. */
	private static final class Console implements StandardOutputListener {
		private final AtomicLong written = new AtomicLong();
		private final Deque<String> lines = new ArrayDeque<>();
		private final StringBuilder line = new StringBuilder();

		@Override
		public synchronized void onOutput(CharSequence output) {
			written.addAndGet(output.length());
			for (int i = 0; i < output.length(); i++) {
				char c = output.charAt(i);
				if (c != '\n') {
					line.append(c);
					continue;
				}
				lines.addLast(line.toString());
				if (lines.size() > 200) lines.removeFirst();
				line.setLength(0);
			}
		}

		synchronized List<String> lines() {
			List<String> out = new ArrayList<>(lines);
			if (line.length() > 0) out.add(line.toString());
			return out;
		}
	}

	private volatile boolean warnedUnavailable;
	private volatile boolean warnedNoDisplay;

	/** Waits for a slot; returns the hidden display to use, or null. Never fails the build over Spawnproof itself. */
	String acquire(Task task, Map<String, Object> request, boolean hidden) {
		Logger log = task.getLogger();
		String path = task.getPath();
		try {
			// The dashboard's Stop, for a game that's stuck: like the task's timeout, it interrupts the task's thread, which stops
			// the game. Only while this task still holds its slot: never a thread that has moved on to other work.
			Thread thread = Thread.currentThread();
			AtomicReference<Client.Lease> mine = new AtomicReference<>();
			Client.Lease lease = Client.acquire(request, message -> log.lifecycle("Spawnproof: {} is {}", path, message), reason -> {
				Client.Lease held = mine.get();
				if (held == null || leases.get(path) != held) return;
				log.error("Spawnproof: {} was {}", path, reason);
				thread.interrupt();
			});
			mine.set(lease);
			Client.Lease old = leases.put(path, lease);
			if (old != null) old.close();
			if (lease.display != null) {
				log.info("Spawnproof: {} draws on hidden display {} ({})", path, lease.display, lease.displayKind);
			} else if (hidden && lease.note != null && !warnedNoDisplay) {
				warnedNoDisplay = true;
				log.lifecycle("Spawnproof: {}", lease.note);
			}
			return lease.display;
		} catch (InterruptedIOException | ClosedByInterruptException e) {
			throw new GradleException("Cancelled while waiting for a game slot", e);
		} catch (IOException | RuntimeException e) {
			if (Thread.currentThread().isInterrupted()) throw new GradleException("Cancelled while waiting for a game slot", e);
			if (!warnedUnavailable) {
				warnedUnavailable = true;
				log.warn("Spawnproof: couldn't reach the game queue, so games in this build don't wait their turn ({})", e.getMessage());
			}
			return null;
		}
	}

	/** Files' content hashes, read once for all of this build's games. */
	Fingerprint.Hashes hashes() {
		return hashes;
	}

	/** A test game has to run (Unchanged): what it's made of, and how its run folder stands, are kept until it's known how it went. */
	void running(String path, String inputs, Supplier<String> madeOf, String rootDir, String projectDir, String beforeFolder, String before) {
		trying.put(path, new Trying(inputs, madeOf, null, rootDir, projectDir, System.currentTimeMillis(), null, beforeFolder, before));
	}

	/**
	 * The game has run and passed. What it's made of is worked out again here, on the task's own thread while the task can
	 * still be asked: it's the same, unless the game wrote a file one of its arguments names.
	 */
	void ran(String path) {
		trying.computeIfPresent(path, (p, t) -> {
			String after = null;
			try {
				if (t.madeOf() != null) after = t.madeOf().get();
			} catch (RuntimeException e) {
				// Not known, then: only what it was made of as it started counts.
			}
			return new Trying(t.inputs(), t.madeOf(), after, t.rootDir(), t.projectDir(), t.startedAt(), t.runFolder(), t.beforeFolder(), t.before());
		});
	}

	/** The game is starting now, and this is how to ask where it ran once it has. */
	void runsIn(String path, Supplier<Path> runFolder) {
		trying.computeIfPresent(path, (p, t) -> new Trying(t.inputs(), t.madeOf(), null, t.rootDir(), t.projectDir(), System.currentTimeMillis(),
			runFolder, t.beforeFolder(), t.before()));
	}

	/** A test game wasn't run again, being what last passed: counted, for the build to say at its end. */
	void notRun(String path, long tookMs) {
		trying.remove(path);
		notRun.incrementAndGet();
		notRunTookMs.addAndGet(tookMs);
	}

	/**
	 * A test game's task is done. One that passed has what it was made of written down as its last pass, with its run
	 * folder as it left it; one that failed loses the pass it had, so nothing skips it next time. A task that didn't run
	 * after all (the build's own condition said no) changes nothing.
	 */
	private void passedOrNot(String path, Trying tried, TaskOperationResult result) {
		if (result instanceof TaskSkippedResult) return;
		// (A run of only some of the tests, which leaves no pass: see Unchanged.)
		if (tried.inputs() == null && result instanceof TaskSuccessResult) return;
		String folder = tried.runFolder() == null ? null : tried.runFolder().get().toAbsolutePath().toString();
		String after = folder == null || tried.inputs() == null || !(result instanceof TaskSuccessResult) ? null
			: Fingerprint.runFolder(Path.of(folder), Path.of(tried.projectDir()), Path.of(tried.rootDir()), hashes);
		if (after == null) {
			Passes.failed(tried.rootDir(), path, folder);
			return;
		}
		// How the folder stood as the game began only counts if that was the folder it then ran in.
		String before = folder.equals(tried.beforeFolder()) ? tried.before() : null;
		long now = System.currentTimeMillis();
		Passes.save(tried.rootDir(), path,
			new Passes.Pass(tried.inputs(), tried.inputsAfter(), folder, before, after, now, now - tried.startedAt()));
	}

	/**
	 * Watches a task's game for signs of life, from now until the task is done (HangWatch). {@code mark} is on the game's
	 * command line, which is how its processes are found among everything this build has started. A game that hangs has
	 * what it was doing kept (Hangs), and is then stopped the way the task's timeout would stop it: by interrupting the
	 * task's thread, which is the one calling this.
	 */
	void watch(Task task, String mark, Map<String, Object> who) {
		long quiet = DaemonConfig.load(Dirs.configFile()).hangMillis();
		if (quiet <= 0) return;
		String path = task.getPath();
		Thread thread = Thread.currentThread();
		Console console = new Console();
		task.getLogging().addStandardOutputListener(console);
		task.getLogging().addStandardErrorListener(console);
		AtomicReference<Watched> mine = new AtomicReference<>();
		HangWatch watch = HangWatch.start(path, new HangWatch.Game() {
			@Override
			public List<ProcessHandle> processes() {
				return HangWatch.marked("-D" + HangWatch.MARK + "=" + mark);
			}

			@Override
			public long written() {
				Path log = log(task);
				try {
					return console.written.get() + (log != null && Files.isRegularFile(log) ? Files.size(log) : 0);
				} catch (IOException e) {
					return console.written.get();
				}
			}
		}, quiet, hang -> {
			Watched w = mine.get();
			// Only this run of this task, still going: never a thread that has moved on to other work.
			if (w == null || watched.get(path) != w) return;
			Map<String, Path> files = new LinkedHashMap<>();
			if (log(task) != null) files.put("latest.log", log(task));
			Path kept = Hangs.keep(who, hang, files, console.lines());
			if (!watched.remove(path, w)) return;
			unhook(w);
			task.getLogger().error("Spawnproof: {}'s game {}", path, Hangs.seen(hang, kept));
			Client.Lease lease = leases.get(path);
			if (lease != null) lease.hung(kept == null ? null : kept.toString());
			thread.interrupt();
			// That stops the game politely. One that's past listening is stopped for good, so its task can end.
			HangWatch.stopForGood(hang.processes(), 10_000);
		});
		Watched w = new Watched(watch, task, console);
		mine.set(w);
		Watched old = watched.put(path, w);
		if (old != null) unwatch(old);
	}

	/** The game's own log, which Minecraft writes in its run folder; null for a task that has no folder to say. */
	private static Path log(Task task) {
		return task instanceof JavaExec exec ? exec.getWorkingDir().toPath().resolve("logs").resolve("latest.log") : null;
	}

	private static void unwatch(Watched w) {
		if (w.watch() != null) w.watch().close();
		unhook(w);
	}

	private static void unhook(Watched w) {
		w.task().getLogging().removeStandardOutputListener(w.console());
		w.task().getLogging().removeStandardErrorListener(w.console());
	}

	/**
	 * Keeps the results the task's game writes for the dashboard, once the task is done (KeptRuns). {@code results} says
	 * which folder they're in, and isn't asked until then: a task may only learn its run folder as it runs, as Loom's do.
	 */
	void keepResultsOf(String path, Supplier<Path> results, Map<String, Object> who) {
		toKeep.put(path, new Keep(results, who, System.currentTimeMillis()));
	}

		TimeLimit timeLimit() {
		return timeLimit;
	}

	@Override
	public void onFinish(FinishEvent event) {
		if (event instanceof TaskFinishEvent finished) {
			String path = finished.getDescriptor().getTaskPath();
			timeLimit.stop(path);
			Watched w = watched.remove(path);
			if (w != null) unwatch(w);
			Client.Lease lease = leases.remove(path);
			if (lease != null) lease.close();
			Keep keep = toKeep.remove(path);
			if (keep != null) keep(keep);
			Trying tried = trying.remove(path);
			if (tried != null) passedOrNot(path, tried, finished.getResult());
		}
	}

	/** Passed or failed, the task's game may have written results; ones left from an earlier run aren't this run's. */
	private static void keep(Keep keep) {
		Path results;
		try {
			results = keep.results().get();
			Path json = results.resolve("results.json");
			if (!Files.isRegularFile(json) || Files.getLastModifiedTime(json).toMillis() < keep.startedAt()) return;
		} catch (IOException e) {
			return;
		} catch (RuntimeException e) {
			// The task couldn't say where its game ran. That's no reason to fail a build, but it's worth a line.
			System.out.println("[spawnproof] couldn't keep the results of " + keep.who().get("task") + " for the dashboard: " + e);
			return;
		}
		KeptRuns.keep(results, keep.who(), DaemonConfig.load(Dirs.configFile()).keepRuns());
	}

	@Override
	public void close() {
		timeLimit.close();
		watched.values().forEach(LeaseService::unwatch);
		watched.clear();
		leases.values().forEach(Client.Lease::close);
		leases.clear();
		// (One game said so itself; a build that left many unrun adds them up.)
		int games = notRun.getAndSet(0);
		long took = notRunTookMs.getAndSet(0);
		if (games > 1) {
			Logging.getLogger(LeaseService.class).lifecycle("Spawnproof: {} test games weren't run again, unchanged since they passed. "
				+ "Last time they took {} between them.", games, Text.duration(took));
		}
	}
}
