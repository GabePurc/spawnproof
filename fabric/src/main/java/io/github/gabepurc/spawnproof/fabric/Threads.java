package io.github.gabepurc.spawnproof.fabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What every thread of the game is doing, written down just before the game is stopped for being stuck: afterwards there's
 * nothing left to ask. It goes to {@code threads.txt} in the results folder, which is kept with the run when the console
 * and the game's log are gone, and to the console too, as far as a game that's closing still has one.
 */
final class Threads {
	private Threads() {}

	/** Writes every thread's stack under {@code why}, and returns where the file is; null if it couldn't be written. */
	static Path write(String why) {
		StringBuilder all = new StringBuilder(why).append('\n');
		Thread.getAllStackTraces().forEach((thread, stack) -> {
			all.append('\n').append(thread.getName()).append(" (").append(thread.getState()).append(")\n");
			for (StackTraceElement line : stack) all.append("\tat ").append(line).append('\n');
		});
		Path file = null;
		try {
			file = Settings.output().resolve("threads.txt");
			Files.createDirectories(file.getParent());
			Files.writeString(file, all, StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			file = null;
		}
		System.out.println("[spawnproof] " + why + (file != null ? " What its threads were doing is in " + file + ", and here:" : " Its threads:"));
		System.out.println(all);
		return file;
	}
}
