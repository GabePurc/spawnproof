package io.github.gabepurc.spawnproof.gradle;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.client.DaemonStarter;
import io.github.gabepurc.spawnproof.run.GameStandIn;
import org.gradle.api.tasks.JavaExec;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Makes a test game a test run on Windows, as {@link TestRunLauncher}'s script does elsewhere: gives the game's java the
 * agent that starts the run in the game's place ({@link GameStandIn}), from a small jar in Spawnproof's state folder.
 */
final class StandInJar {
	/** The run is Java 17, and so is the agent. */
	private static final int OLDEST_JAVA = 17;

	private StandInJar() {}

	/** Puts it on a task that's about to start its game. Returns null, or why it can't. */
	static String putOn(JavaExec game) {
		int java = game.getJavaLauncher().isPresent() ? game.getJavaLauncher().get().getMetadata().getLanguageVersion().asInt() : OLDEST_JAVA;
		if (java < OLDEST_JAVA) return "on Windows that takes a game on Java " + OLDEST_JAVA + " or newer, and this one runs on " + java;
		try {
			String classpath = DaemonStarter.classpath().toString();
			game.jvmArgs("-javaagent:" + jar());
			game.environment(GameStandIn.JAVA, DaemonStarter.java());
			game.environment(GameStandIn.CLASSPATH, classpath);
			return null;
		} catch (IOException e) {
			return "what stands in for the game couldn't be written (" + e.getMessage() + ")";
		}
	}

	/** The jar, named by what's in it: a running test run may have the last one open, which Windows won't write over. */
	private static Path jar() throws IOException {
		String entry = GameStandIn.class.getName().replace('.', '/') + ".class";
		byte[] agent;
		try (InputStream in = GameStandIn.class.getClassLoader().getResourceAsStream(entry)) {
			if (in == null) throw new IOException("no " + entry + " in Spawnproof");
			agent = in.readAllBytes();
		}
		Path jar;
		try {
			String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(agent), 0, 8);
			jar = Dirs.state().resolve("launchers").resolve(hash).resolve(GameStandIn.JAR);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		if (Files.isRegularFile(jar)) return jar;
		Files.createDirectories(jar.getParent());
		Path temp = Files.createTempFile(jar.getParent(), "stand-in", ".tmp");
		Manifest manifest = new Manifest();
		manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
		manifest.getMainAttributes().putValue("Premain-Class", GameStandIn.class.getName());
		try (OutputStream out = Files.newOutputStream(temp); JarOutputStream entries = new JarOutputStream(out, manifest)) {
			entries.putNextEntry(new JarEntry(entry));
			entries.write(agent);
			entries.closeEntry();
		}
		try {
			Files.move(temp, jar, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			// Another build got there first, with the same thing.
			Files.deleteIfExists(temp);
			if (!Files.isRegularFile(jar)) throw e;
		}
		return jar;
	}
}
