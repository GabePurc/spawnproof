package io.github.gabepurc.spawnproof.test;

import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;

import java.nio.file.Path;

/**
 * What a test is given: the game, and ways to record what it finds. Everything it records goes into the run's results, in
 * order: {@code results.json} for programs, {@code report.txt} for people, {@code junit.xml} for CI.
 */
public interface TestContext {
	/**
	 * The game: making worlds, waiting for ticks, pressing keys, running code on the client. It's Fabric API's client game
	 * test context under Spawnproof's own name, so what's written about that one holds for this.
	 */
	ClientGameTestContext game();

	/** This test's name ({@link SpawnproofTest#name()}). */
	String name();

	/** Starts a part of the test. The checks after it are listed under it, until the next section. */
	void section(String name);

	/** A check, recorded either way. The test goes on when it fails. Returns {@code ok}, to act on it. */
	boolean check(String name, boolean ok);

	/** A check with what went wrong when it fails ("server corrected 3 moves: ..."), recorded with it. */
	boolean check(String name, boolean ok, String detailIfFailed);

	/** A check on a number: passes when {@code min <= value <= max}. The value is recorded either way, to compare runs. */
	boolean check(String name, double value, double min, double max);

	/** A check that two things are equal; when not, both are recorded ("expected 0x8e2b2b, got 0x2b8e2b"). */
	boolean checkEqual(String name, Object expected, Object actual);

	/** A check the rest of the test needs (the horse spawned): when it fails, the test stops there. */
	void require(String name, boolean ok);

	/** Stops the test as failed, for a reason. */
	void fail(String reason);

	/** A line in the report, under the current section. */
	void note(String format, Object... args);

	/** Takes a screenshot, listed with the test's results; returns where it's saved ({@code screenshots/<test>/<name>.png}). */
	Path screenshot(String name);

	/** A file for the test's own output (a trace, a table of numbers), in {@code files/<test>/}; listed with the results. */
	Path file(String name);

	/**
	 * Waits {@code ticks} ticks with nobody watching: the game draws one frame a tick where it otherwise draws about six,
	 * so the wait is over several times sooner. Ticks are still ticks, client and server in step, and the game's clock
	 * moves on as far as it would have.
	 *
	 * <p>For a stretch where only where things end up matters: a horse crossing a field, a crop growing. Not for one whose
	 * checks look at what's drawn between ticks, how smoothly a camera turns say: with a frame a tick, what the game does
	 * from frame to frame isn't what it does in play. On real time ({@code spawnproof.clock=real}) it just waits.
	 */
	void fastForward(int ticks);

	/**
	 * The same for anything that waits: until it's closed, the game draws one frame a tick.
	 *
	 * <pre>{@code
	 * try (FastForward quick = t.fastForward()) {
	 *     game.waitFor(mc -> mc.player.getX() > 100);
	 * }
	 * }</pre>
	 */
	FastForward fastForward();

	/** Starts collecting the game log's warnings and errors, until closed: to check none were logged ("moved wrongly"). */
	LogWatch watchLog();
}
