package io.github.gabepurc.spawnproof.run;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * What's kept of a game that hung, in Spawnproof's state folder ({@code hangs/}): what it was doing, which is only there to
 * see until it's stopped, and its log, which the next run of the same task writes over. Without these a hang can be
 * stopped but not explained.
 *
 * <p>Each hang gets a folder named for when it was noticed and which task it was:
 * <ul>
 * <li>{@code hang.json}: whose game it was, what was seen, and what was kept;
 * <li>{@code threads-<pid>.txt}: a thread dump of each of the game's JVMs, taken with the JDK's {@code jcmd};
 * <li>the files it was given to keep: the game's log, its console.
 * </ul>
 * Only the last few are kept.
 */
public final class Hangs {
	/** How many hangs are kept. */
	static final int KEEP = 20;
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
	/** How long a JVM gets to say what its threads are doing. One that can't answer in this time isn't going to. */
	private static final long DUMP_WITHIN_SECONDS = 20;

	private Hangs() {}

	public static Path folder() {
		return Dirs.state().resolve("hangs");
	}

	/**
	 * Keeps what there is to learn from a hung game, before it's stopped. {@code who} says whose game it was (project, task,
	 * dir, branch, label), {@code files} are the files to copy, by the names to keep them under (ones that aren't there are
	 * left out), and {@code console} is the end of what the game printed, if that's in no file. Returns the folder, or null
	 * if nothing could be kept. Never throws: the game is stopped either way.
	 */
	public static Path keep(Map<String, Object> who, HangWatch.Hang hang, Map<String, Path> files, List<String> console) {
		try {
			String task = String.valueOf(who.get("task")).replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
			Path dir = unused(folder().resolve(LocalDateTime.now().format(STAMP) + (task.isEmpty() ? "" : "-" + task)));
			Files.createDirectories(dir);
			Map<String, Object> record = new LinkedHashMap<>(who);
			record.put("noticedAt", Instant.now().toString());
			record.put("quietSeconds", hang.quietMillis() / 1000);
			List<Map<String, Object>> processes = new ArrayList<>();
			for (ProcessHandle p : hang.processes()) {
				Map<String, Object> process = new LinkedHashMap<>();
				process.put("pid", p.pid());
				process.put("command", p.info().command().orElse(null));
				if (isJava(p)) {
					String file = "threads-" + p.pid() + ".txt";
					String problem = threadDump(p, dir.resolve(file));
					process.put(problem == null ? "threads" : "noThreads", problem == null ? file : problem);
				}
				processes.add(process);
			}
			record.put("processes", processes);
			List<String> kept = new ArrayList<>();
			for (Map.Entry<String, Path> file : files.entrySet()) {
				if (!Files.isRegularFile(file.getValue())) continue;
				Files.copy(file.getValue(), dir.resolve(file.getKey()), StandardCopyOption.REPLACE_EXISTING);
				kept.add(file.getKey());
			}
			if (console != null && !console.isEmpty()) {
				Files.write(dir.resolve("console.txt"), console, StandardCharsets.UTF_8);
				kept.add("console.txt");
			}
			record.put("files", kept);
			Files.writeString(dir.resolve("hang.json"), Json.pretty(record), StandardCharsets.UTF_8);
			trim();
			return dir;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/**
	 * What happened, for the console and the results: "stopped making progress: it used no processor time and wrote nothing
	 * for 2m 00s, so it was stopped. What its threads were doing, and its log, are kept in ...".
	 */
	public static String seen(HangWatch.Hang hang, Path kept) {
		return "stopped making progress: it used no processor time and wrote nothing for " + MergedResults.duration(hang.quietMillis())
			+ ", so it was stopped. " + (kept != null ? "What its threads were doing, and its log, are kept in " + kept
				: "Nothing could be kept of what it was doing");
	}

	/** Two hangs in the same second, of the same task: the second gets a number. */
	private static Path unused(Path dir) {
		Path free = dir;
		for (int n = 2; Files.exists(free); n++) free = dir.resolveSibling(dir.getFileName() + "-" + n);
		return free;
	}

	private static boolean isJava(ProcessHandle process) {
		String command = process.info().command().orElse("");
		String name = command.substring(Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\')) + 1);
		return name.startsWith("java");
	}

	/**
	 * Has a JVM write what its threads are doing to {@code to}, with {@code jcmd} from its own JDK, or failing that from
	 * this one. Returns null if it did, or why it couldn't.
	 */
	static String threadDump(ProcessHandle jvm, Path to) {
		Path jcmd = null;
		List<Path> homes = new ArrayList<>();
		jvm.info().command().map(Path::of).map(Path::getParent).ifPresent(homes::add);
		homes.add(Path.of(System.getProperty("java.home"), "bin"));
		for (Path bin : homes) {
			for (String name : List.of("jcmd", "jcmd.exe")) {
				if (jcmd == null && Files.isExecutable(bin.resolve(name))) jcmd = bin.resolve(name);
			}
		}
		if (jcmd == null) return "no jcmd beside its java: it runs on a JRE, which can't ask a JVM what it's doing";
		try {
			Process asked = new ProcessBuilder(jcmd.toString(), Long.toString(jvm.pid()), "Thread.print", "-l")
				.redirectErrorStream(true).redirectOutput(to.toFile()).start();
			asked.getOutputStream().close();
			if (!asked.waitFor(DUMP_WITHIN_SECONDS, TimeUnit.SECONDS)) {
				asked.destroyForcibly();
				return "it didn't answer jcmd in " + DUMP_WITHIN_SECONDS + " seconds: the whole JVM is frozen, not only the game's threads";
			}
			if (asked.exitValue() != 0) return "jcmd couldn't ask it (exit code " + asked.exitValue() + "): see " + to.getFileName();
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return "interrupted while asking";
		} catch (IOException e) {
			return "couldn't run " + jcmd + ": " + e.getMessage();
		}
	}

	/** Lets go of the oldest hangs beyond {@link #KEEP}. Their names start with the time, so sorting by name sorts by age. */
	private static void trim() {
		List<Path> all = new ArrayList<>();
		try (Stream<Path> list = Files.list(folder())) {
			list.filter(Files::isDirectory).forEach(all::add);
		} catch (IOException e) {
			return;
		}
		all.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
		for (int i = KEEP; i < all.size(); i++) {
			try {
				MergedResults.deleteTree(all.get(i));
			} catch (IOException ignored) {
				// What's left goes next time.
			}
		}
	}
}
