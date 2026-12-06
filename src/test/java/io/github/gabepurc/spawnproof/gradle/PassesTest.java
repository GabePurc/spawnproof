package io.github.gabepurc.spawnproof.gradle;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What's written down of a test game task's last run, and what it lets a later run reuse. */
class PassesTest {
	@TempDir
	Path temp;

	@BeforeEach
	void setUp() {
		System.setProperty("spawnproof.home", temp.resolve("home").toString());
	}

	@AfterEach
	void tearDown() {
		System.clearProperty("spawnproof.home");
	}

	@Test
	void aPassIsKeptForItsTaskInItsCheckout() {
		assertNull(Passes.read("/code/horses", ":26.3:runClientGameTest"), "nothing has run yet");
		Passes.Pass pass = new Passes.Pass("made-of-this", "made-of-this-and-its-report", "/code/horses/run", "found-so", "left-so", 1000, 208_000);
		Passes.save("/code/horses", ":26.3:runClientGameTest", pass);
		assertEquals(pass, Passes.read("/code/horses", ":26.3:runClientGameTest"));
		assertNull(Passes.read("/code/horses", ":1.21.1:runClientGameTest"), "another build's task");
		assertNull(Passes.read("/code/horses-worktree", ":26.3:runClientGameTest"), "the same task in another checkout");
	}

	@Test
	void aPassCoversAGameMadeOfTheSameStartingWhereItLeftOffOrBegan() {
		Passes.Pass pass = new Passes.Pass("made-of-this", "made-of-this-and-its-report", "/code/horses/run", "found-so", "left-so", 1000, 208_000);
		assertTrue(pass.passedWith("made-of-this"));
		assertTrue(pass.passedWith("made-of-this-and-its-report"), "the same with a file the passing game wrote itself");
		assertFalse(pass.passedWith("made-of-that"));
		assertTrue(pass.startsFrom("left-so"), "nobody has touched the folder since");
		assertTrue(pass.startsFrom("found-so"), "the build put the folder back as the passing game found it");
		assertFalse(pass.startsFrom("something-else"));
		assertFalse(pass.startsFrom(null), "a folder too big to look through matches nothing");
		// A first pass doesn't know how its folder stood before: only as it left it.
		assertFalse(new Passes.Pass("made-of-this", null, "/code/horses/run", null, "left-so", 1000, 208_000).startsFrom(null));
	}

	@Test
	void aFailureStrikesThePassAndKeepsWhereTheGameRuns() {
		Passes.save("/code/horses", ":runClientGameTest", new Passes.Pass("made-of-this", "made-of-this", "/code/horses/run", "found-so", "left-so", 1000, 9000));
		Passes.failed("/code/horses", ":runClientGameTest", null);
		Passes.Pass after = Passes.read("/code/horses", ":runClientGameTest");
		assertFalse(after.passedWith("made-of-this"), "whatever it's made of, it has no pass now");
		assertEquals("/code/horses/run", after.runFolder(), "where it runs is only learned by running it, so that's kept");
		assertFalse(after.startsFrom("left-so"));

		Passes.failed("/code/horses", ":runClientGameTest", "/code/horses/another-run");
		assertEquals("/code/horses/another-run", Passes.read("/code/horses", ":runClientGameTest").runFolder());
		Passes.failed("/code/horses", ":neverRan", null);
		assertNull(Passes.read("/code/horses", ":neverRan"), "a failure of a task nothing is known of leaves nothing");
	}
}
