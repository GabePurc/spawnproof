package io.github.gabepurc.spawnproof;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** The program that starts games on a desktop that isn't shown. */
@EnabledOnOs(OS.WINDOWS)
class HiddenDesktopTest {
	private static final Path JAVA = Path.of(System.getProperty("java.home"), "bin", "java.exe");

	@BeforeEach
	void setUp(@TempDir Path home) {
		System.setProperty("spawnproof.home", home.resolve("a home").toString());
	}

	@AfterEach
	void tearDown() {
		System.clearProperty("spawnproof.home");
	}

	/** Stands in for a game: says its arguments, then which desktop it's on, as what it starts is on the same one. */
	public static final class Game {
		public static void main(String[] args) throws Exception {
			for (int i = 1; i < args.length; i++) System.out.println(args[i]);
			System.out.flush();
			new ProcessBuilder(args[0], "--check").inheritIO().start().waitFor();
			System.exit(7);
		}
	}

	/** Stays until it's stopped. */
	public static final class Sleeper {
		public static void main(String[] args) throws Exception {
			System.out.println(ProcessHandle.current().pid());
			Thread.sleep(60_000);
		}
	}

	private static List<String> game(Class<?> main, String... args) {
		List<String> command = new ArrayList<>(List.of("-cp", System.getProperty("java.class.path"), main.getName()));
		command.addAll(List.of(args));
		return command;
	}

	private static List<String> said(List<String> start, List<String> game) throws Exception {
		List<String> command = new ArrayList<>(start);
		command.addAll(game);
		Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
		List<String> lines = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().toList();
		assertEquals(7, p.waitFor(), "the game's own exit code: " + lines);
		return lines;
	}

	@Test
	void aCommandRunsOnTheDesktopItsGiven() throws Exception {
		String program = HiddenDesktop.program().toString();
		assertEquals(List.of("two words", "C:\\a b\\", HiddenDesktop.NAME),
			said(List.of(program, HiddenDesktop.NAME, JAVA.toString()), game(Game.class, program, "two words", "C:\\a b\\")));
	}

	@Test
	void aStandInForJavaHidesWhileThereIsAHiddenDisplay() throws Exception {
		String program = HiddenDesktop.program().toString();
		String java = HiddenDesktop.java(JAVA).toString();
		assertNotEquals(HiddenDesktop.NAME, said(List.of(java), game(Game.class, program)).get(0));
		Files.createDirectories(Dirs.displayFile().getParent());
		Files.writeString(Dirs.displayFile(), HiddenDesktop.NAME);
		assertEquals(List.of("two words", HiddenDesktop.NAME), said(List.of(java), game(Game.class, program, "two words")));
		assertEquals(java, HiddenDesktop.java(JAVA).toString(), "the same java gets the same stand-in");
	}

	@Test
	void theGameGoesWithWhatStartedIt() throws Exception {
		List<String> command = new ArrayList<>(List.of(HiddenDesktop.program().toString(), HiddenDesktop.NAME, JAVA.toString()));
		command.addAll(game(Sleeper.class));
		Process p = new ProcessBuilder(command).start();
		ProcessHandle game = ProcessHandle.of(Long.parseLong(p.inputReader().readLine())).orElseThrow();
		p.destroyForcibly();
		try {
			game.onExit().get(10, TimeUnit.SECONDS);
		} finally {
			game.destroyForcibly();
		}
	}
}
