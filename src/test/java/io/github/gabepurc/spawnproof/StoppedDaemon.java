package io.github.gabepurc.spawnproof;

import io.github.gabepurc.spawnproof.cli.Main;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Stops the daemon a test started in a home of its own, so the test's folder can be deleted. */
public final class StoppedDaemon {
	private StoppedDaemon() {}

	/**
	 * Stops it, and waits for it to have closed its log, which it does a moment after it says it has stopped. Windows won't
	 * delete a file that's still open, nor the folder it's in.
	 */
	public static void in(Path home) throws InterruptedException {
		PrintStream quiet = new PrintStream(OutputStream.nullOutputStream());
		Main.run(new String[] {"stop", "--force"}, quiet, quiet);
		long deadline = System.currentTimeMillis() + 10_000;
		while (System.currentTimeMillis() < deadline) {
			try {
				Files.deleteIfExists(home.resolve("state/daemon.log"));
				return;
			} catch (IOException stillOpen) {
				Thread.sleep(50);
			}
		}
	}
}
