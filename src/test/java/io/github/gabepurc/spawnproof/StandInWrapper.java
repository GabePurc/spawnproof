package io.github.gabepurc.spawnproof;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * A stand-in for a mod's Gradle wrapper, for tests of what Spawnproof does with a build rather than of the build. It runs
 * the main method of one of the tests' own classes, which gets the arguments and the folder Gradle would.
 */
public final class StandInWrapper {
	private StandInWrapper() {}

	/** Puts gradlew and gradlew.bat in a folder. The class may use nothing outside itself but Java. */
	public static void in(Path dir, Class<?> main) throws IOException {
		String classes;
		try {
			classes = Path.of(main.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
		} catch (URISyntaxException e) {
			throw new IOException(e);
		}
		String run = "\"" + Path.of(System.getProperty("java.home"), "bin", "java") + "\" -cp \"" + classes + "\" " + main.getName();
		Path script = dir.resolve("gradlew");
		Files.writeString(script, "#!/bin/sh\nexec " + run + " \"$@\"\n");
		if (!Dirs.isWindows()) Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
		Files.writeString(dir.resolve("gradlew.bat"), "@" + run + " %*\r\n");
	}
}
