package io.github.gabepurc.spawnproof.run;

import io.github.gabepurc.spawnproof.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What counts as a sign of life, and what's kept of a game that shows none. */
class HangWatchTest {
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

	private static final long SECOND = 1_000_000_000L;

	@Test
	void aGameThatWorksOrWritesIsAliveHoweverLongItTakes() {
		HangWatch.Progress game = new HangWatch.Progress();
		long used = 0;
		long written = 0;
		assertEquals(0, game.look(0, used, written), "the first look is where the count starts");
		// An hour of work without a word: half a core, far above what an idle process uses.
		for (int s = 5; s <= 3600; s += 5) assertEquals(0, game.look(s * SECOND, used += 5 * SECOND / 2, written));
		// Then waiting on something with nothing to do, but saying so now and again.
		assertEquals(5000, game.look(3605 * SECOND, used, written));
		assertEquals(10_000, game.look(3610 * SECOND, used, written));
		assertEquals(0, game.look(3615 * SECOND, used, ++written), "a line on its console is a sign of life");
	}

	@Test
	void aGameThatDoesNeitherHasBeenQuietSinceItLastDid() {
		HangWatch.Progress game = new HangWatch.Progress();
		game.look(0, 0, 0);
		assertEquals(0, game.look(5 * SECOND, 2 * SECOND, 0));
		// What a frozen JVM's housekeeping uses, a few thousandths of a second each look, isn't the game doing anything.
		long used = 2 * SECOND;
		for (int s = 10; s <= 120; s += 5) assertEquals((s - 5) * 1000L, game.look(s * SECOND, used += SECOND / 500, 0));
		assertEquals(120_000, game.look(125 * SECOND, used, 0), "two minutes without a sign of life");
	}

	@Test
	void aChangeOfProcessStartsTheCountAgain() {
		HangWatch.Progress game = new HangWatch.Progress();
		game.look(0, 10 * SECOND, 0);
		assertEquals(5000, game.look(5 * SECOND, 10 * SECOND, 0));
		// Less used than before: these aren't the processes that were looked at last time.
		assertEquals(0, game.look(10 * SECOND, SECOND, 0));
		game.forget();
		assertEquals(0, game.look(60 * SECOND, SECOND, 0), "and after a stretch with no process to look at");
	}

	@Test
	void aWatchSetToZeroWatchesNothing() {
		assertNull(HangWatch.start("off", null, 0, hang -> { }));
	}

	private static Map<String, Object> who(String task) {
		Map<String, Object> who = new LinkedHashMap<>();
		who.put("project", "horses");
		who.put("task", task);
		who.put("dir", "/code/horses");
		who.put("branch", "main");
		return who;
	}

	@Test
	void whatsKnownOfAHungGameIsKeptWhereTheNextRunWontWriteOverIt() throws IOException {
		Path log = Files.writeString(temp.resolve("latest.log"), "[00:53:49] Created window\n");
		Map<String, Path> files = new LinkedHashMap<>();
		files.put("latest.log", log);
		files.put("crash.txt", temp.resolve("there-is-no-such-file"));
		// (No processes: a game that went between being noticed and being looked at.)
		HangWatch.Hang hang = new HangWatch.Hang(List.of(), 125_000);
		Path kept = Hangs.keep(who(":1.20.4-forge:runClientGameTestRideCClient"), hang, files, List.of("opening the window"));

		assertEquals(Hangs.folder(), kept.getParent());
		assertTrue(kept.getFileName().toString().matches("\\d{8}-\\d{6}-1\\.20\\.4-forge-runClientGameTestRideCClient"), kept.toString());
		assertEquals("[00:53:49] Created window\n", Files.readString(kept.resolve("latest.log")));
		assertEquals(List.of("opening the window"), Files.readAllLines(kept.resolve("console.txt")));
		Map<String, Object> record = Json.parseObject(Files.readString(kept.resolve("hang.json")));
		assertEquals("horses", record.get("project"));
		assertEquals(125L, Json.num(record, "quietSeconds", -1));
		assertEquals(List.of("latest.log", "console.txt"), Json.strings(record, "files"), "only what was there to keep");

		assertEquals("stopped making progress: it used no processor time and wrote nothing for 2m 05s, so it was stopped. "
			+ "What its threads were doing, and its log, are kept in " + kept, Hangs.seen(hang, kept));
		assertTrue(Hangs.seen(hang, null).endsWith("so it was stopped. Nothing could be kept of what it was doing"));

		// The same task hanging again in the same second gets a folder of its own.
		Path again = Hangs.keep(who(":1.20.4-forge:runClientGameTestRideCClient"), hang, Map.of(), null);
		assertFalse(again.equals(kept));
		assertTrue(Files.exists(kept.resolve("hang.json")) && Files.exists(again.resolve("hang.json")));
	}

	@Test
	void onlyTheLastFewHangsAreKept() throws IOException {
		Files.createDirectories(Hangs.folder());
		for (int day = 1; day <= Hangs.KEEP + 3; day++) {
			Files.createDirectories(Hangs.folder().resolve(String.format("202601%02d-120000-old", day)));
		}
		Path newest = Hangs.keep(who(":runClientGameTest"), new HangWatch.Hang(List.of(), 120_000), Map.of(), null);
		try (Stream<Path> kept = Files.list(Hangs.folder())) {
			List<String> names = kept.map(p -> p.getFileName().toString()).sorted().toList();
			assertEquals(Hangs.KEEP, names.size());
			assertEquals("20260105-120000-old", names.get(0), "the oldest four went");
			assertEquals(newest.getFileName().toString(), names.get(names.size() - 1));
		}
	}
}
