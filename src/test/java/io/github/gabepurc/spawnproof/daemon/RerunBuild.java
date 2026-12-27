package io.github.gabepurc.spawnproof.daemon;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The build in RerunsTest, run by its stand-in Gradle wrapper: it notes what it was asked to run, waits while its folder has
 * a file named hold, and fails if there's one named fail.txt.
 */
final class RerunBuild {
	private RerunBuild() {}

	public static void main(String[] args) throws Exception {
		System.out.println("fake gradle " + String.join(" ", args));
		Files.writeString(Path.of("args.txt"), String.join(" ", args));
		while (Files.exists(Path.of("hold"))) Thread.sleep(100);
		System.exit(Files.exists(Path.of("fail.txt")) ? 1 : 0);
	}
}
