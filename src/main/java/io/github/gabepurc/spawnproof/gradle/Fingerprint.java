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
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * What a test game is made of, as one value: if it's the same as when the game last passed, the game would do the same
 * again, and needn't run ({@link Unchanged}).
 *
 * <p>It covers what decides how a game goes: everything on its classpath, by content (the mod's classes, the tests,
 * Minecraft and every library), the Java it runs on, its main class, its JVM and program arguments, the files those
 * arguments name (an argument file and what it names in turn, the launch settings Loom writes), what the build sets in its
 * environment, and whatever else the task says is an input of its own. It doesn't cover what the game inherits from the
 * shell the build was started in, which is mostly the machine's own, or the hardware and its drivers: a pass is only ever
 * reused on the machine it happened on.
 *
 * <p>The task's own inputs matter because only Loom's tasks have the game's whole command line ready beforehand.
 * ModDevGradle and ForgeGradle put the classpath, the environment and some arguments in place as the game starts, which is
 * after it's decided whether it has to: until then they're only in those inputs.
 *
 * <p>What the game is made of is noted once, before it runs, since starting it changes the task. Files are read when it's
 * asked how they stand ({@link #now}).
 */
final class Fingerprint {
	/** A folder with more files than this isn't one to read through on every build. */
	private static final int MOST_FILES = 20_000;
	/** A file longer than this isn't a list of arguments or libraries. */
	private static final long LONGEST_LIST = 4 << 20;
	/** The environment the queue sets for a game: the display it's given. */
	private static final Set<String> QUEUES = Set.of("DISPLAY", "WAYLAND_DISPLAY", "XDG_SESSION_TYPE");
	/** What stands for a run folder that isn't worth looking through: the project's own folder, where everything changes. */
	static final String NOT_LOOKED_AT = "not looked at";

	/** What the game is made of besides files: its Java, its main class, its environment and the like. */
	private final List<String> settings = new ArrayList<>();
	private final List<String> arguments = new ArrayList<>();
	private final Set<File> files = new LinkedHashSet<>();
	private final Path rootDir;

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

	/** {@code game} as it stands to be started. {@code rootDir} is the build's folder. */
	Fingerprint(JavaExec game, Path rootDir) {
		this.rootDir = rootDir;
		// Spawnproof itself has a hand in how a game runs.
		settings.add("spawnproof " + Version.VERSION);
		JavaLauncher java = game.getJavaLauncher().getOrNull();
		settings.add("java " + (java != null ? java.getMetadata().getJavaRuntimeVersion() + " " + java.getExecutablePath() : game.getExecutable()));
		settings.add("main " + game.getMainClass().getOrNull());
		for (String arg : game.getAllJvmArgs()) {
			if (!isMark(arg)) arguments.add(arg);
		}
		// (Where the game's own begin.)
		settings.add("jvm arguments " + arguments.size());
		arguments.addAll(game.getArgs());
		for (CommandLineArgumentProvider more : game.getArgumentProviders()) more.asArguments().forEach(arguments::add);
		// What the build set in the game's environment, which is whatever differs from this build's own. (Where the game draws
		// is the queue's to say, and no part of what the game is.)
		for (Map.Entry<String, Object> set : new TreeMap<>(game.getEnvironment()).entrySet()) {
			String name = set.getKey();
			if (QUEUES.contains(name) || name.startsWith("SPAWNPROOF_")) continue;
			String value = String.valueOf(set.getValue());
			if (!value.equals(System.getenv(name))) settings.add("env " + name + "=" + value);
		}
		for (Map.Entry<String, Object> input : new TreeMap<>(game.getInputs().getProperties()).entrySet()) {
			settings.add("input " + input.getKey() + "=" + inWords(input.getValue()));
		}
		files.addAll(game.getClasspath().getFiles());
		files.addAll(game.getInputs().getFiles().getFiles());
	}

	/** The one value it all comes to, with every file as it is now. */
	String now(Hashes hashes) throws IOException {
		List<String> lines = new ArrayList<>(settings);
		for (String arg : arguments) argument(lines, arg, hashes);
		for (File entry : files) {
			Path path = entry.toPath();
			if (Files.isDirectory(path)) lines.add("folder " + folder(path, hashes));
			else if (Files.isRegularFile(path)) lines.add("file " + entry.getName() + " " + hashes.of(path));
			else lines.add("missing " + path);
		}
		return hash(lines);
	}

	/** The mark the hang watch finds the game by, which is new every build, and nothing the game reads. */
	private static boolean isMark(String arg) {
		return arg.startsWith("-D" + HangWatch.MARK + "=");
	}

	/**
	 * An input's value, the same in every build that gives it the same one. A kind of thing that might not print the same
	 * twice is only named.
	 */
	private static String inWords(Object value) {
		if (value instanceof Map<?, ?> map) {
			TreeMap<String, String> sorted = new TreeMap<>();
			map.forEach((k, v) -> {
				if (!HangWatch.MARK.equals(String.valueOf(k))) sorted.put(String.valueOf(k), inWords(v));
			});
			return sorted.toString();
		}
		if (value instanceof Iterable<?> list) {
			List<String> words = new ArrayList<>();
			for (Object item : list) {
				if (!(item instanceof String arg && isMark(arg))) words.add(inWords(item));
			}
			// (A set has no order to go by.)
			if (value instanceof Set<?>) Collections.sort(words);
			return words.toString();
		}
		if (value == null || value instanceof CharSequence || value instanceof Number || value instanceof Boolean || value instanceof Enum<?>
			|| value instanceof File) return String.valueOf(value);
		return "a " + value.getClass().getName();
	}

	/** An argument, and what it points at: the content of a file it names, or of a folder of the build's it names. */
	private void argument(List<String> lines, String arg, Hashes hashes) throws IOException {
		lines.add("arg " + arg);
		Path path = named(arg);
		if (path == null) return;
		if (Files.isRegularFile(path)) {
			lines.add("  is " + hashes.of(path));
			listed(lines, path, new HashSet<>(Set.of(path)), hashes);
		} else if (Files.isDirectory(path) && path.startsWith(rootDir) && !path.equals(rootDir)) {
			lines.add("  holds " + folder(path, hashes));
		}
	}

	/**
	 * The files a file names, a line each: an argument file's arguments, or a list of libraries, which ModDevGradle's games
	 * read from a file named in their argument file. {@code seen} is every file looked at so far, so none is read twice.
	 */
	private static void listed(List<String> lines, Path file, Set<Path> seen, Hashes hashes) throws IOException {
		if (Files.size(file) > LONGEST_LIST || file.toString().endsWith(".jar")) return;
		String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
		for (String line : text.lines().toList()) {
			String arg = line.strip();
			// An argument file quotes an argument with a space in it, and doubles its backslashes.
			if (arg.length() > 1 && arg.startsWith("\"") && arg.endsWith("\"")) arg = arg.substring(1, arg.length() - 1);
			Path path = named(arg.replace("\\\\", "\\"));
			if (path == null || !Files.isRegularFile(path) || !seen.add(path)) continue;
			lines.add("  lists " + path + " " + hashes.of(path));
			listed(lines, path, seen, hashes);
		}
	}

	/** The absolute path an argument names, alone or as {@code @file} or {@code -Dname=file}, or null if it names none. */
	private static Path named(String arg) {
		String named = arg.startsWith("@") ? arg.substring(1) : arg.startsWith("-D") && arg.contains("=") ? arg.substring(arg.indexOf('=') + 1) : arg;
		if (named.isEmpty() || named.length() > 4096 || named.contains("\n")) return null;
		try {
			Path path = Path.of(named);
			return path.isAbsolute() ? path : null;
		} catch (RuntimeException notAPath) {
			return null;
		}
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
