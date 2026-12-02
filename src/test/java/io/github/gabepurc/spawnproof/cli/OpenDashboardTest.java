package io.github.gabepurc.spawnproof.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What {@code spawnproof dashboard} says once it has started the app. Scripts stand in for the app here. */
@DisabledOnOs(OS.WINDOWS)
class OpenDashboardTest {
	@TempDir
	Path temp;
	private Path log;

	@BeforeEach
	void setUp() {
		System.setProperty("spawnproof.home", temp.resolve("spawnproof").toString());
		log = temp.resolve("spawnproof/state/dashboard.log");
	}

	@AfterEach
	void tearDown() {
		System.clearProperty("spawnproof.home");
	}

	private Path app(String script) throws IOException {
		Path app = temp.resolve("spawnproof-dashboard");
		Files.writeString(app, "#!/bin/sh\n" + script + "\n");
		Files.setPosixFilePermissions(app, PosixFilePermissions.fromString("rwxr-xr-x"));
		return app;
	}

	/** Opens the app, and gives back what the command said with its exit code on the first line. */
	private String open(Path app) throws IOException {
		ByteArrayOutputStream said = new ByteArrayOutputStream();
		int code = Main.open(app, log, new PrintStream(said, true, StandardCharsets.UTF_8));
		return code + "\n" + said.toString(StandardCharsets.UTF_8);
	}

	@Test
	void anAppThatKeepsRunningWasOpened() throws IOException {
		assertEquals("0\nOpened the dashboard.\n", open(app("exec sleep 4")));
	}

	@Test
	void anAppThatHandsOverToTheOneRunningWasOpenedToo() throws IOException {
		// The app, finding a dashboard already running, asks it to open its window and goes away without an error.
		assertEquals("0\nOpened the dashboard.\n", open(app("exit 0")));
	}

	@Test
	void anAppThatStopsAtOnceDidntStartAndItsReasonIsShown() throws IOException {
		Files.createDirectories(log.getParent());
		Files.writeString(log, "what an earlier start said\n");
		String said = open(app("echo 'error while loading shared libraries: libwebkit2gtk-4.1.so.0: cannot open shared object file' >&2; exit 127"));
		assertTrue(said.startsWith("1\nThe dashboard app didn't start: "), said);
		assertTrue(said.contains("stopped at once (exit code 127)."), said);
		assertTrue(said.contains("It said:\n  error while loading shared libraries: libwebkit2gtk-4.1.so.0"), said);
		assertFalse(said.contains("an earlier start"), "only what this start said: " + said);
		assertTrue(said.contains("(All of it is in " + log + ".)"), said);
		assertFalse(said.contains("FUSE"), "nothing about AppImages when that isn't what went wrong: " + said);
		assertTrue(Files.readString(log).startsWith("what an earlier start said\n"), "the log is added to, not replaced");
	}

	@Test
	void anAppImageThatCantBeMountedGetsWhatToDoAboutIt() throws IOException {
		String said = open(app("echo 'fuse: failed to exec fusermount3: No such file or directory' >&2; "
			+ "echo 'Cannot mount AppImage, please check your FUSE setup.' >&2; exit 127"));
		assertTrue(said.startsWith("1\nThe dashboard app didn't start: "), said);
		assertTrue(said.contains("  Cannot mount AppImage, please check your FUSE setup."), said);
		assertTrue(said.contains("An AppImage needs FUSE to run. Install it") && said.contains(".deb instead"), said);
	}
}
