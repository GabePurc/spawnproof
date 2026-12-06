package io.github.gabepurc.spawnproof.gradle;

import io.github.gabepurc.spawnproof.Version;
import io.github.gabepurc.spawnproof.run.HangWatch;
import org.gradle.api.tasks.JavaExec;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.process.CommandLineArgumentProvider;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * What a test game is made of, as one value: if it's the same as when the game last passed, the game would do the same
 * again, and needn't run ({@link Unchanged}).
 *
 * <p>It covers what decides how a game goes: everything on its classpath, by content (the mod's classes, the tests,
 * Minecraft and every library), the Java it runs on, its main class, its JVM and program arguments, the files those
 * arguments name (an argument file, the launch settings Loom writes), and what the build sets in its environment. It
 * doesn't cover what the game inherits from the shell the build was started in, which is mostly the machine's own, or the
 * hardware and its drivers: a pass is only ever reused on the machine it happened on.
 */
final class Fingerprint {
	/** A folder with more files than this isn't one to read through on every build. */
	private static final int MOST_FILES = 20_000;
	/** The environment the queue sets for a game: the display it's given. */
	private static final java.util.Set<String> QUEUES = java.util.Set.of("DISPLAY", "WAYLAND_DISPLAY", "XDG_SESSION_TYPE");
	/** What stands for a run folder that isn't worth looking through: the project's own folder, where everything changes. */
	static final String NOT_LOOKED_AT = "not looked at";

	private Fingerprint() {}

	/**
	 * Files' content hashes, remembered for the length of a build by where a file is, how big and when it changed: the
	 * games of one build share most of their classpath, which is then read once.
	 */
	static final class Hashes {
		private final Map<String, String> known = new ConcurrentHashMap<>();

		String of(Path file) throws IOException {
			String key = file.toAbsolutePath() + "|" + Files.size(file) + "|" + Files.getLastModifiedTime(file).toMillis();
			String hash = known.get(key);
			if (hash == null) {
				MessageDigest sha = sha();
				byte[] buffer = new byte[1 << 16];
				try (InputStream in = Files.newInputStream(file)) {
					for (int n; (n = in.read(buffer)) > 0; ) sha.update(buffer, 0, n);
				}
				hash = HexFormat.of().formatHex(sha.digest());
				known.put(key, hash);
			}
			return hash;
		}
	}

	/** The game's inputs, as it stands to be started. {@code rootDir} is the build's folder. */
	static String of(JavaExec game, Path rootDir, Hashes hashes) throws IOException {
		List<String> lines = new ArrayList<>();
		// Spawnproof itself has a hand in how a game runs.
		lines.add("spawnproof " + Version.VERSION);
		JavaLauncher java = game.getJavaLauncher().getOrNull();
		lines.add("java " + (java != null ? java.getMetadata().getJavaRuntimeVersion() + " " + java.getExecutablePath() : game.getExecutable()));
		lines.add("main " + game.getMainClass().getOrNull());
		for (String arg : game.getAllJvmArgs()) {
			// (The mark the hang watch finds the game by is new every build, and nothing the game reads.)
			if (!arg.startsWith("-D" + HangWatch.MARK + "=")) argument(lines, "jvm", arg, rootDir, hashes);
		}
		List<String> args = new ArrayList<>(game.getArgs());
		for (CommandLineArgumentProvider more : game.getArgumentProviders()) more.asArguments().forEach(args::add);
		for (String arg : args) argument(lines, "arg", arg, rootDir, hashes);
		// What the build set in the game's environment, which is whatever differs from this build's own. (Where the game draws
		// is the queue's to say, and no part of what the game is.)
		for (Map.Entry<String, Object> set : new java.util.TreeMap<>(game.getEnvironment()).entrySet()) {
			String name = set.getKey();
			if (QUEUES.contains(name) || name.startsWith("SPAWNPROOF_")) continue;
			String value = String.valueOf(set.getValue());
			if (!value.equals(System.getenv(name))) lines.add("env " + name + "=" + value);
		}
		for (File entry : game.getClasspath().getFiles()) {
			Path path = entry.toPath();
			if (Files.isDirectory(path)) lines.add("folder " + folder(path, hashes));
			else if (Files.isRegularFile(path)) lines.add("file " + entry.getName() + " " + hashes.of(path));
			else lines.add("missing " + path);
		}
		return hash(lines);
	}

	/** An argument, and what it points at: the content of a file it names, or of a folder of the build's it names. */
	private static void argument(List<String> lines, String kind, String arg, Path rootDir, Hashes hashes) throws IOException {
		lines.add(kind + " " + arg);
		String named = arg.startsWith("@") ? arg.substring(1) : arg.startsWith("-D") && arg.contains("=") ? arg.substring(arg.indexOf('=') + 1) : arg;
		if (named.isEmpty() || named.length() > 4096 || named.contains("\n")) return;
		Path path;
		try {
			path = Path.of(named);
		} catch (RuntimeException notAPath) {
			return;
		}
		if (!path.isAbsolute()) return;
		if (Files.isRegularFile(path)) lines.add("  is " + hashes.of(path));
		else if (Files.isDirectory(path) && path.startsWith(rootDir) && !path.equals(rootDir)) lines.add("  holds " + folder(path, hashes));
	}

	/** A folder's content: every file in it, by where it is and what's in it. */
	static String folder(Path dir, Hashes hashes) throws IOException {
		List<Path> files;
		try (Stream<Path> walk = Files.walk(dir)) {
			files = walk.filter(Files::isRegularFile).limit(MOST_FILES + 1L).sorted().toList();
		}
		if (files.size() > MOST_FILES) throw new IOException(dir + " has more than " + MOST_FILES + " files");
		List<String> lines = new ArrayList<>();
		for (Path file : files) lines.add(dir.relativize(file).toString().replace(File.separatorChar, '/') + " " + hashes.of(file));
		return hash(lines);
	}

	/**
	 * A run folder as it stands: where a game would start from (its settings, the worlds and mods already there), and what
	 * the last game left for the build to read. A folder that isn't there counts as an empty one, which is what a game
	 * finds either way. The project's own folder, where a task with no run folder of its own runs, isn't looked through:
	 * {@link #NOT_LOOKED_AT} stands for it. Null if it can't be told (too big to read through), which matches nothing.
	 */
	static String runFolder(Path dir, Path projectDir, Path rootDir, Hashes hashes) {
		if (dir.equals(projectDir) || dir.equals(rootDir)) return NOT_LOOKED_AT;
		try {
			if (!Files.isDirectory(dir)) return hash(List.of());
			return folder(dir, hashes);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private static String hash(List<String> lines) {
		MessageDigest sha = sha();
		for (String line : lines) {
			sha.update(line.getBytes(StandardCharsets.UTF_8));
			sha.update((byte) '\n');
		}
		return HexFormat.of().formatHex(sha.digest());
	}

	private static MessageDigest sha() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
