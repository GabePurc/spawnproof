package io.github.gabepurc.spawnproof.gradle;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.client.Client;
import io.github.gabepurc.spawnproof.daemon.DaemonConfig;
import io.github.gabepurc.spawnproof.run.KeptRuns;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.logging.Logger;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.tooling.events.FinishEvent;
import org.gradle.tooling.events.OperationCompletionListener;
import org.gradle.tooling.events.task.TaskFinishEvent;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
			Client.Lease lease = leases.remove(path);
			if (lease != null) lease.close();
			Keep keep = toKeep.remove(path);
			if (keep != null) keep(keep);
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
		leases.values().forEach(Client.Lease::close);
		leases.clear();
	}
}
