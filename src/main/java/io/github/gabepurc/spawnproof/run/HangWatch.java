package io.github.gabepurc.spawnproof.run;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.HiddenDesktop;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Notices a game that has stopped making progress, from outside it: one that uses no processor time and writes nothing for
 * a while. A slow test keeps its game busy, so however long it takes it's left alone, which a time limit couldn't promise.
 * A game frozen as it starts, or deadlocked with nothing left running, isn't busy at all.
 *
 * <p>A game that's busy and stuck (drawing no frames while its server ticks on, say) looks alive from here. The tests' own
 * runtime watches for that from inside: see {@code Clock} in Spawnproof for Fabric.
 *
 * <p>A game with a debugger attached is never given up on: stopped at a breakpoint, it looks exactly like a hang.
 */
public final class HangWatch implements AutoCloseable {
	/**
	 * The system property a build gives each test game, with a value no other process has: the game's command line then
	 * says which task's game it is.
	 */
	public static final String MARK = "spawnproof.game";
	/** How often the game is looked at. */
	static final long LOOK_EVERY_MILLIS = 5_000;
	/**
	 * Less processor time than this share of the clock is none. A frozen game's housekeeping threads (the garbage
	 * collector's, the sound mixer's) use a fraction of this; a game drawing a menu at its slowest uses many times it.
	 */
	static final double IDLE = 0.01;

	/** What the watch looks at. */
	public interface Game {
		/** The game's processes now: its JVM, a script that wraps it. None before it has started, or once it's gone. */
		List<ProcessHandle> processes();

		/** A count that grows whenever the game writes something: a line on its console, more in its log. */
		long written();
	}

	/** What was seen when the game was given up on. */
	public record Hang(List<ProcessHandle> processes, long quietMillis) {}

	private final Thread thread;

	private HangWatch(Thread thread) {
		this.thread = thread;
	}

	/**
	 * Watches {@code game} until it's closed, and tells {@code onHang} (once, on the watch's own thread) if the game shows no
	 * sign of life for {@code quietMillis}. Null, watching nothing, when that's zero: the watch is turned off.
	 */
	public static HangWatch start(String name, Game game, long quietMillis, Consumer<Hang> onHang) {
		if (quietMillis <= 0) return null;
		Thread thread = new Thread(() -> watch(game, quietMillis, Math.min(LOOK_EVERY_MILLIS, Math.max(100, quietMillis / 4)), onHang),
			"spawnproof-hang-watch " + name);
		thread.setDaemon(true);
		thread.start();
		return new HangWatch(thread);
	}

	private static void watch(Game game, long quietMillis, long every, Consumer<Hang> onHang) {
		Progress progress = new Progress();
		try {
			while (true) {
				Thread.sleep(every);
				List<ProcessHandle> processes = game.processes();
				if (processes.isEmpty()) {
					// Not started yet, or between one process and the next: nothing to judge.
					progress.forget();
					continue;
				}
				for (ProcessHandle p : processes) if (debugged(p)) return;
				long used = used(processes);
				if (used < 0) return; // This system doesn't say how much processor time a process has used.
				// (nanoTime stands still while the machine sleeps, so waking up isn't mistaken for a long silence.)
				long quiet = progress.look(System.nanoTime(), used, game.written());
				if (quiet >= quietMillis) {
					onHang.accept(new Hang(processes, quiet));
					return;
				}
			}
		} catch (InterruptedException closed) {
			// The game is over.
		} catch (RuntimeException e) {
			// A watch that goes wrong watches no more: the game is left to end as it would have.
		}
	}

	/** The game is over, or no longer this watch's to judge. */
	@Override
	public void close() {
		thread.interrupt();
	}

	/**
	 * How long a game has shown no sign of life, from one look to the next. Any writing counts as life; so does processor
	 * time, above what an idle process uses.
	 */
	static final class Progress {
		private long lookedAt = -1;
		private long used;
		private long written;
		private long aliveAt;

		/** Takes a look: the clock, the processor time used so far (both in nanoseconds), and the count of what's written. */
		long look(long now, long usedNow, long writtenNow) {
			boolean alive = lookedAt < 0 || writtenNow != written || usedNow < used || usedNow - used >= IDLE * (now - lookedAt);
			if (alive) aliveAt = now;
			lookedAt = now;
			used = usedNow;
			written = writtenNow;
			return (now - aliveAt) / 1_000_000;
		}

		void forget() {
			lookedAt = -1;
		}
	}

	/** The processor time these processes and everything they started have used, in nanoseconds; -1 if it can't be told. */
	static long used(List<ProcessHandle> processes) {
		Map<Long, ProcessHandle> all = new LinkedHashMap<>();
		for (ProcessHandle p : processes) {
			all.put(p.pid(), p);
			p.descendants().forEach(child -> all.put(child.pid(), child));
		}
		long total = 0;
		boolean known = false;
		for (ProcessHandle p : all.values()) {
			Duration cpu = p.info().totalCpuDuration().orElse(null);
			if (cpu == null) continue;
			known = true;
			total += cpu.toNanos();
		}
		return known ? total : -1;
	}

	/**
	 * Makes sure processes that were asked to stop have: any still there after {@code graceMillis} is past listening, and is
	 * stopped for good with everything it started. A hung game often is: it can't run what it does on the way out.
	 */
	public static void stopForGood(List<ProcessHandle> processes, long graceMillis) {
		long deadline = System.nanoTime() + graceMillis * 1_000_000;
		try {
			while (System.nanoTime() < deadline && processes.stream().anyMatch(ProcessHandle::isAlive)) Thread.sleep(200);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		for (ProcessHandle p : processes) {
			if (!p.isAlive()) continue;
			p.descendants().forEach(ProcessHandle::destroyForcibly);
			p.destroyForcibly();
		}
	}

	/** Whether a debugger can attach to this process: its JVM was started to listen for one. */
	static boolean debugged(ProcessHandle process) {
		String command = commandLine(process);
		return command.contains("-agentlib:jdwp") || command.contains("-Xrunjdwp");
	}

	/** This process's descendants whose command line has {@code marker} in it: how a build finds the game it started. */
	public static List<ProcessHandle> marked(String marker) {
		List<ProcessHandle> started = ProcessHandle.current().descendants().toList();
		if (Dirs.isWindows()) {
			Map<ProcessHandle, String> commandLines = WindowsCommandLines.of(started);
			return started.stream().filter(p -> {
				String commandLine = commandLines.getOrDefault(p, "");
				// (What stands in for a hidden game was started with the same command line, but it isn't the game.)
				return commandLine.contains(marker) && !commandLine.contains(GameStandIn.JAR) && !HiddenDesktop.isStandIn(p);
			}).toList();
		}
		return started.stream().filter(p -> commandLine(p).contains(marker)).toList();
	}

	/** A process's whole command line, as far as this system tells it; empty if it doesn't. */
	static String commandLine(ProcessHandle process) {
		if (Dirs.isWindows()) return WindowsCommandLines.of(List.of(process)).getOrDefault(process, "");
		// Linux says all of it here. Java's own reading of it stops at a page, which a game's command line can outrun.
		Path proc = Path.of("/proc", Long.toString(process.pid()), "cmdline");
		try {
			if (Files.isReadable(proc)) return new String(Files.readAllBytes(proc), StandardCharsets.UTF_8).replace('\0', ' ');
		} catch (IOException | RuntimeException gone) {
			// The process ended, or isn't ours to read.
		}
		return process.info().commandLine().orElse("");
	}
}
