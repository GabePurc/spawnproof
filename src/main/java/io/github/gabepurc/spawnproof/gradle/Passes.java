package io.github.gabepurc.spawnproof.gradle;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Each test game task's last run on this machine, in Spawnproof's state folder ({@code passes/}): what the game was made
 * of ({@link Fingerprint}) if it passed, where it ran, and how that folder stood before and after. A task of a checkout
 * has one file. When the task fails, what it was made of is struck out, so only a pass is ever there to reuse; where it
 * ran is kept, since that's only learned by running it.
 */
final class Passes {
	private Passes() {}

	/**
	 * A task's last run. {@code inputs} is what the game was made of as it started, or null if it didn't pass, and
	 * {@code inputsAfter} the same once it had run: they differ when the game wrote a file one of its arguments names, a
	 * report say. {@code runFolder} is where it ran; {@code before} is how that folder stood as the game started (null if
	 * that wasn't known yet), and {@code after} how the game left it.
	 */
	record Pass(String inputs, String inputsAfter, String runFolder, String before, String after, long passedAt, long tookMs) {
		/**
		 * Whether a game made of {@code now} would be this pass over again: made of what the passing game started as, or of
		 * what it left, which is the same but for files it wrote itself.
		 */
		boolean passedWith(String now) {
			return inputs != null && (inputs.equals(now) || now.equals(inputsAfter));
		}

		/**
		 * Whether a run folder standing as {@code now} is one this pass covers: untouched since the pass, or just as it was
		 * when the passing game started (a build that clears the folder before every game puts it back there).
		 */
		boolean startsFrom(String now) {
			return now != null && (now.equals(after) || now.equals(before));
		}
	}

	static Path folder() {
		return Dirs.state().resolve("passes");
	}

	/** {@code dir} is the build's folder, which with the task's path says which task of which checkout. */
	private static Path file(String dir, String task) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest((dir + "\n" + task).getBytes(StandardCharsets.UTF_8));
			return folder().resolve(HexFormat.of().formatHex(hash, 0, 12) + ".json");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The task's last run, or null if it hasn't run here. */
	static Pass read(String dir, String task) {
		try {
			Map<String, Object> m = Json.parseObject(Files.readString(file(dir, task), StandardCharsets.UTF_8));
			// (Two tasks' names could come to the same file: only its own counts.)
			if (!dir.equals(Json.str(m, "dir")) || !task.equals(Json.str(m, "task"))) return null;
			return new Pass(Json.str(m, "inputs"), Json.str(m, "inputsAfter"), Json.str(m, "runFolder"), Json.str(m, "before"),
				Json.str(m, "after"), Json.num(m, "passedAt", 0), Json.num(m, "tookMs", 0));
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** The task ran, and this is how. Never throws: a pass that can't be written down is a game that runs again next time. */
	static void save(String dir, String task, Pass pass) {
		try {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("dir", dir);
			m.put("task", task);
			m.put("inputs", pass.inputs());
			m.put("inputsAfter", pass.inputsAfter());
			m.put("runFolder", pass.runFolder());
			m.put("before", pass.before());
			m.put("after", pass.after());
			m.put("passedAt", pass.passedAt());
			m.put("tookMs", pass.tookMs());
			Path file = file(dir, task);
			Files.createDirectories(file.getParent());
			// Whole or not at all: another build may be reading it.
			Path part = Files.createTempFile(file.getParent(), ".pass-", ".part");
			Files.writeString(part, Json.pretty(m), StandardCharsets.UTF_8);
			Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException | RuntimeException e) {
			// Not written: the game runs next time.
		}
	}

	/**
	 * The task didn't pass: whatever it's made of, it runs again next time. {@code runFolder} is where it ran, or null to
	 * keep what was known of that.
	 */
	static void failed(String dir, String task, String runFolder) {
		Pass last = read(dir, task);
		String folder = runFolder != null ? runFolder : last != null ? last.runFolder() : null;
		if (folder == null && last == null) return;
		save(dir, task, new Pass(null, null, folder, null, null, 0, 0));
	}
}
