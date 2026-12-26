package io.github.gabepurc.spawnproof.run;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.HiddenDesktop;
import io.github.gabepurc.spawnproof.Json;
import io.github.gabepurc.spawnproof.Wire;
import io.github.gabepurc.spawnproof.StoppedDaemon;
import io.github.gabepurc.spawnproof.client.Client;
import io.github.gabepurc.spawnproof.cli.Main;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Test runs in real builds, against a real daemon in a home of its own. The "game" is a stand-in that talks to the run as
 * Spawnproof for Fabric does: it lists its tests, takes them one at a time, and writes each one's results as a part.
 */
class TestRunFunctionalTest {
	@TempDir
	Path temp;
	private Path home;
	private Path project;

	/**
	 * The stand-in game. Its tests are a, b, c and d, or the ones in spawnproof.tests; fake.failing fails some, fake.stuck
	 * hangs in one, crash exits.
	 */
	private static final String FAKE_GAME = """
		import java.io.*;
		import java.net.*;
		import java.nio.channels.*;
		import java.nio.charset.StandardCharsets;
		import java.nio.file.*;
		import java.util.*;

		public class FakeGame {
			public static void main(String[] args) throws Exception {
				if (!Files.isRegularFile(Path.of("setup.txt"))) throw new IllegalStateException("the build's setup wasn't copied in");
				String socket = System.getenv("SPAWNPROOF_DISPATCH");
				int game = Integer.parseInt(System.getenv("SPAWNPROOF_GAME"));
				String where = System.getProperty("fake.where", "");
				if (!where.isEmpty()) new ProcessBuilder(where, "--check").redirectOutput(new File("where.txt")).start().waitFor();
				Path out = Path.of(System.getenv("SPAWNPROOF_OUTPUT"));
				List<String> all = List.of("a", "crash", "b", "c", "d");
				String asked = System.getProperty("spawnproof.tests", "");
				List<String> picked = asked.isEmpty() ? List.of("a", "b", "c", "d") : List.of(asked.split(","));
				Set<String> failing = new HashSet<>(List.of(System.getProperty("fake.failing", "").split(",")));
				SocketChannel ch = SocketChannel.open(StandardProtocolFamily.UNIX);
				ch.connect(UnixDomainSocketAddress.of(socket));
				Writer w = new OutputStreamWriter(Channels.newOutputStream(ch), StandardCharsets.UTF_8);
				BufferedReader r = new BufferedReader(new InputStreamReader(Channels.newInputStream(ch), StandardCharsets.UTF_8));
				StringBuilder tests = new StringBuilder();
				for (String t : all) {
					if (tests.length() > 0) tests.append(',');
					tests.append("{\\"name\\":\\"" + t + "\\",\\"class\\":\\"Fake\\",\\"mod\\":\\"fake\\",\\"kind\\":\\"spawnproof\\",\\"runByDefault\\":"
						+ !t.equals("crash") + ",\\"picked\\":" + picked.contains(t) + "}");
				}
				w.write("{\\"type\\":\\"hello\\",\\"game\\":" + game + ",\\"tests\\":[" + tests + "],\\"problems\\":[],\\"blocked\\":null,"
					+ "\\"run\\":{\\"clock\\":\\"frames\\",\\"clockName\\":\\"frame clock\\",\\"graphics\\":\\"low\\",\\"selection\\":{\\"tests\\":[],\\"skip\\":[]},"
					+ "\\"game\\":{\\"minecraft\\":\\"26.3\\",\\"loader\\":\\"fake\\"}}}\\n");
				w.flush();
				int n = 0;
				while (true) {
					w.write("{\\"type\\":\\"next\\"}\\n");
					w.flush();
					String line = r.readLine();
					if (line == null || !line.startsWith("run ")) break;
					String name = line.substring(4);
					System.out.println("[spawnproof] " + name + ": started");
					if (name.equals("crash")) System.exit(3);
					if (name.equals(System.getProperty("fake.stuck"))) {
						Files.writeString(Path.of("stuck.txt"), "" + ProcessHandle.current().pid());
						Thread.sleep(120_000);
					}
					Thread.sleep(700);
					boolean ok = !failing.contains(name);
					Path shot = out.resolve("screenshots/" + name + "/shot.png");
					Files.createDirectories(shot.getParent());
					Files.writeString(shot, "a picture of " + name);
					String result = "{\\"name\\":\\"" + name + "\\",\\"status\\":\\"" + (ok ? "passed" : "failed") + "\\",\\"class\\":\\"Fake\\",\\"mod\\":\\"fake\\","
						+ "\\"durationMs\\":700,\\"ticks\\":40,\\"fastForwardedTicks\\":10,\\"checkCount\\":1,\\"failedChecks\\":" + (ok ? 0 : 1) + ","
						+ "\\"checks\\":[{\\"name\\":\\"works\\",\\"ok\\":" + ok + "}],"
						+ "\\"screenshots\\":[{\\"name\\":\\"shot\\",\\"path\\":\\"screenshots/" + name + "/shot.png\\"}]}";
					String part = "{\\"result\\":" + result + ",\\"report\\":\\"## " + name + ": " + (ok ? "PASSED" : "FAILED") + "\\\\n  "
						+ (ok ? "PASS" : "FAIL") + "  works\\\\n\\",\\"junit\\":{\\"xml\\":\\"  <testsuite name=\\\\\\"" + name + "\\\\\\"/>\\\\n\\",\\"cases\\":1,"
						+ "\\"failures\\":" + (ok ? 0 : 1) + ",\\"errors\\":0}}";
					Path file = out.resolve("parts/" + (++n) + ".json");
					Files.createDirectories(file.getParent());
					Files.writeString(file, part);
					w.write("{\\"type\\":\\"done\\",\\"test\\":\\"" + name + "\\",\\"part\\":" + "\\"" + file.toString().replace("\\\\", "\\\\\\\\") + "\\",\\"leaving\\":null}\\n");
					w.flush();
				}
				ch.close();
			}
		}
		""";

	/**
	 * A game run on its own, without a test run: it writes its results as Spawnproof for Fabric would, and a test fails.
	 * With fake.quiet it stops before it has written any.
	 */
	private static final String ONE_GAME = """
		import java.nio.file.*;

		public class OneGame {
			public static void main(String[] args) throws Exception {
				if (!System.getProperty("fake.quiet", "").isEmpty()) System.exit(1);
				Path out = Path.of("spawnproof");
				Files.createDirectories(out.resolve("screenshots/hat"));
				Files.writeString(out.resolve("screenshots/hat/front.png"), "a picture of a hat");
				Files.writeString(out.resolve("results.json"), "{\\"format\\":\\"spawnproof-results\\",\\"version\\":1,\\"status\\":\\"failed\\","
					+ "\\"counts\\":{\\"tests\\":1,\\"failed\\":1},\\"tests\\":[{\\"name\\":\\"hat\\",\\"status\\":\\"failed\\",\\"checks\\":[],"
					+ "\\"screenshots\\":[{\\"name\\":\\"front\\",\\"path\\":\\"screenshots/hat/front.png\\"}]}]}");
				System.exit(1);
			}
		}
		""";

	@BeforeEach
	void setUp() throws IOException {
		home = temp.resolve("home");
		Files.createDirectories(home.resolve("config"));
		Files.writeString(home.resolve("config/config.properties"), "slots=2\ndisplay=none\n");
		System.setProperty("spawnproof.home", home.toString());
		project = temp.resolve("mod");
		Files.createDirectories(project.resolve("src/main/java"));
		Files.writeString(project.resolve("settings.gradle"), "plugins { id 'io.github.gabepurc.spawnproof' }\nrootProject.name = 'mod'\n");
		Files.writeString(project.resolve("build.gradle"), String.join("\n",
			"plugins { id 'java' }",
			"def runFolder = file('run')",
			"tasks.register('runClientGameTest', JavaExec) {",
			"\tclasspath = sourceSets.main.runtimeClasspath",
			"\tmainClass = 'FakeGame'",
			"\tworkingDir = runFolder",
			"\tsystemProperty 'fake.failing', findProperty('fakeFailing') ?: ''",
			"\tsystemProperty 'fake.stuck', findProperty('fakeStuck') ?: ''",
			"\tsystemProperty 'fake.where', findProperty('fakeWhere') ?: ''",
			"\tdoFirst {",
			"\t\trunFolder.mkdirs()",
			"\t\tnew File(runFolder, 'setup.txt').text = 'what the build puts in the run folder'",
			"\t}",
			"}",
			"tasks.register('runClientGameTestAlone', JavaExec) {",
			"\tclasspath = sourceSets.main.runtimeClasspath",
			"\tmainClass = 'OneGame'",
			"\tworkingDir = runFolder",
			"\tdoFirst { runFolder.mkdirs() }",
			"}",
			"// As Loom's run tasks are: the task is only pointed at its run folder as it runs, just before its game starts.",
			"abstract class LateFolderRun extends JavaExec {",
			"\t@Internal File lateFolder",
			"\t@Override void exec() {",
			"\t\tlateFolder.mkdirs()",
			"\t\tworkingDir = lateFolder",
			"\t\tsuper.exec()",
			"\t}",
			"}",
			"tasks.register('runClientGameTestAsLoom', LateFolderRun) {",
			"\tclasspath = sourceSets.main.runtimeClasspath",
			"\tmainClass = 'OneGame'",
			"\tlateFolder = runFolder",
			"\tsystemProperty 'fake.quiet', findProperty('fakeQuiet') ?: ''",
			"}",
			""));
		Files.writeString(project.resolve("src/main/java/FakeGame.java"), FAKE_GAME);
		Files.writeString(project.resolve("src/main/java/OneGame.java"), ONE_GAME);
	}

	@AfterEach
	void tearDown() throws InterruptedException {
		StoppedDaemon.in(home);
		System.clearProperty("spawnproof.home");
	}

	private GradleRunner runner(Map<String, String> extraEnv, String... args) {
		Map<String, String> env = new HashMap<>(System.getenv());
		env.remove("CI");
		env.put("SPAWNPROOF_HOME", home.toString());
		env.putAll(extraEnv);
		List<String> all = new ArrayList<>(List.of(args));
		all.add("--stacktrace");
		return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath().withEnvironment(env).withArguments(all).forwardOutput();
	}

	private Map<String, Object> results() throws IOException {
		return Json.parseObject(Files.readString(project.resolve("run/spawnproof/results.json")));
	}

	private static List<String> names(Map<String, Object> results) {
		List<String> out = new ArrayList<>();
		for (Map<String, Object> t : Json.list(results, "tests")) out.add(Json.str(t, "name"));
		return out;
	}

	@Test
	void splitsTheTestsAcrossGamesAndMergesTheirResults() throws IOException {
		BuildResult result = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2", "-PfakeFailing=c").buildAndFail();
		Map<String, Object> r = results();
		assertEquals("failed", r.get("status"), result.getOutput());
		assertEquals(List.of("a", "b", "c", "d"), names(r));
		List<Map<String, Object>> games = Json.list(r, "games");
		assertEquals(2, games.size(), "two games ran: " + games);
		for (Map<String, Object> g : games) assertFalse(Json.strings(g, "tests").isEmpty(), "each game took tests: " + games);
		assertEquals(3, Json.num(Json.obj(r, "counts"), "passed", -1));
		assertEquals(1, Json.num(Json.obj(r, "counts"), "failed", -1));

		String report = Files.readString(project.resolve("run/spawnproof/report.txt"));
		assertTrue(report.contains("## c: FAILED"), report);
		assertTrue(report.contains("across 2 games"), report);
		// Each test says how many of its ticks it fast-forwarded (the stand-in's say 10 of 40); the run adds them up.
		assertEquals(160, Json.num(Json.obj(r, "clock"), "ticks", -1));
		assertEquals(40, Json.num(Json.obj(r, "clock"), "fastForwardedTicks", -1));
		assertTrue(report.contains("ticks a second, 40 of 160 ticks fast-forwarded."), report);
		String junit = Files.readString(project.resolve("run/spawnproof/junit.xml"));
		assertTrue(junit.contains("<testsuites name=\"spawnproof\" tests=\"4\" failures=\"1\""), junit);
		assertTrue(Files.isRegularFile(project.resolve("run/spawnproof/screenshots/a/shot.png")), "the screenshots are brought together");
		List<Map<String, Object>> kept = KeptRuns.all();
		assertEquals(1, kept.size(), "the run is kept for the dashboard: " + kept);
		assertEquals("test run", kept.get(0).get("how"));
		assertEquals("mod", kept.get(0).get("project"));
		assertEquals(List.of("c"), Json.strings(kept.get(0), "notPassed"));
		assertTrue(Files.isRegularFile(KeptRuns.folder().resolve(Json.str(kept.get(0), "id")).resolve("screenshots/a/shot.png")));
		assertTrue(Files.isRegularFile(project.resolve("run/games/1/output.log")));

		String output = result.getOutput();
		assertTrue(output.contains("[spawnproof game 1]"), output);
		assertTrue(output.contains("[spawnproof] FAIL c > works"), output);
	}

	@Test
	void picksTestsFromTheCommandLineAndRerunsOnlyWhatFailed() throws IOException {
		runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2", "-PfakeFailing=b,d").buildAndFail();
		assertEquals(List.of("a", "b", "c", "d"), names(results()));

		// Only what failed, with b fixed in the meantime.
		runner(Map.of(), "runClientGameTest", "-Pspawnproof.onlyFailures", "-PfakeFailing=d").buildAndFail();
		Map<String, Object> rerun = results();
		assertEquals(List.of("b", "d"), names(rerun));
		assertTrue(Json.bool(Json.obj(rerun, "selection"), "onlyFailures"));

		runner(Map.of(), "runClientGameTest", "-Pspawnproof.onlyFailures").build();
		assertEquals(List.of("d"), names(results()), "b passed last time, so it isn't run again");

		BuildResult nothing = runner(Map.of(), "runClientGameTest", "-Pspawnproof.onlyFailures").build();
		assertTrue(nothing.getOutput().contains("Nothing failed in the last run"), nothing.getOutput());
		assertEquals(List.of(), names(results()));

		// The command line's tests reach the game (spawnproof.tests), and an on-request test runs when named.
		runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=1", "-Pspawnproof.tests=c,a").build();
		assertEquals(List.of("a", "c"), names(results()), "in their listed order");
	}

	@Test
	void aGameThatCrashesTakesOnlyItsTestWithIt() throws IOException {
		BuildResult result = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=1", "-Pspawnproof.tests=a,crash,b,c").buildAndFail();
		Map<String, Object> r = results();
		assertEquals(List.of("a", "crash", "b", "c"), names(r));
		Map<String, Object> crash = Json.list(r, "tests").get(1);
		assertEquals("error", crash.get("status"), result.getOutput());
		assertTrue(Json.str(Json.obj(crash, "error"), "message").contains("exit code 3"), crash.toString());
		for (int i : new int[] {0, 2, 3}) assertEquals("passed", Json.list(r, "tests").get(i).get("status"), "the rest ran: " + r);
		assertEquals(2, Json.list(r, "games").size(), "a second game took over from the first: " + Json.list(r, "games"));
		assertTrue(result.getOutput().contains("in place of game 1"), result.getOutput());
	}

	@Test
	void onCiTheGamesRunWithoutTheQueue() throws IOException {
		runner(Map.of("CI", "true"), "runClientGameTest", "-Pspawnproof.games=2").build();
		assertEquals("passed", results().get("status"));
		assertEquals(4, names(results()).size());
		assertFalse(Files.exists(Dirs.socket()), "no daemon was started");
		assertTrue(KeptRuns.all().isEmpty(), "nobody looks at results kept on CI");
	}

	@Test
	void worksWithTheConfigurationCache() throws IOException {
		// (Asked for both times: the second is what just passed, and would be left unrun.)
		runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2", "--configuration-cache", "-Pspawnproof.rerun").build();
		Files.delete(project.resolve("run/spawnproof/results.json"));
		BuildResult again = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2", "--configuration-cache", "-Pspawnproof.rerun").build();
		assertTrue(again.getOutput().contains("Reusing configuration cache"), again.getOutput());
		assertEquals(2, Json.list(results(), "games").size());
	}

	@Test
	void aGameOnItsOwnHasItsResultsKeptToo() throws IOException {
		runner(Map.of(), "runClientGameTestAlone").buildAndFail();
		List<Map<String, Object>> kept = KeptRuns.all();
		assertEquals(1, kept.size(), "kept though its task failed: " + kept);
		assertEquals("one game", kept.get(0).get("how"));
		assertEquals(":runClientGameTestAlone", kept.get(0).get("task"));
		assertTrue(Files.isRegularFile(KeptRuns.folder().resolve(Json.str(kept.get(0), "id")).resolve("screenshots/hat/front.png")));
	}

	@Test
	void aGameWhoseRunFolderIsSetAsItRunsHasItsResultsKept() throws IOException {
		runner(Map.of(), "runClientGameTestAsLoom").buildAndFail();
		List<Map<String, Object>> kept = KeptRuns.all();
		assertEquals(1, kept.size(), "found in the run folder, which the task didn't have before it ran: " + kept);
		assertEquals(":runClientGameTestAsLoom", kept.get(0).get("task"));
		assertEquals(List.of("hat"), Json.strings(kept.get(0), "notPassed"));
		assertTrue(Files.isRegularFile(KeptRuns.folder().resolve(Json.str(kept.get(0), "id")).resolve("screenshots/hat/front.png")));

		// A game that stops before it writes any results leaves the last run's where they were.
		runner(Map.of(), "runClientGameTestAsLoom", "-PfakeQuiet=true").buildAndFail();
		assertTrue(Files.isRegularFile(project.resolve("run/spawnproof/results.json")), "the earlier run's results are still there");
		assertEquals(1, KeptRuns.all().size(), "and they aren't taken for this run's");
	}

	@Test
	void theDaemonServesTheKeptRunsAndALiveStatus() throws IOException {
		runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2").build();
		String id = Json.str(KeptRuns.all().get(0), "id");

		List<Map<String, Object>> projects = Json.list(Client.call(Map.of("type", "projects"), false), "projects");
		assertEquals("mod", Json.str(projects.get(0), "name"), projects.toString());
		assertEquals(id, Json.str(Json.obj(projects.get(0), "lastRun"), "id"));
		assertEquals(project.toRealPath().toString(), Json.str(Json.list(projects.get(0), "checkouts").get(0), "dir"));

		List<Map<String, Object>> runs = Json.list(Client.call(Map.of("type", "runs", "project", "mod"), false), "runs");
		assertEquals(List.of(id), runs.stream().map(r -> Json.str(r, "id")).toList());

		Map<String, Object> run = Client.call(Map.of("type", "run", "id", id), false);
		assertEquals(4, Json.list(Json.obj(run, "results"), "tests").size());
		assertTrue(Files.isDirectory(Path.of(Json.str(run, "folder"))));
		IOException notOne = assertThrows(IOException.class, () -> Client.call(Map.of("type", "run", "id", "../../config"), false));
		assertTrue(notOne.getMessage().startsWith("no kept run"), notOne.getMessage());

		try (Wire wire = Wire.connect(Dirs.socket())) {
			assertEquals("welcome", wire.read().get("type"));
			wire.send(Map.of("type", "follow"));
			for (int i = 0; i < 2; i++) {
				Map<String, Object> status = wire.read();
				assertEquals("status", status.get("type"), "status after status, for as long as the dashboard listens");
				assertEquals(KeptRuns.folder().toAbsolutePath().toString(), status.get("runsFolder"));
			}
		}
	}

	@Test
	void withoutTheSettingTheGameRunsOnItsOwn() throws IOException {
		// The stand-in needs a run to talk to, so on its own it fails: what matters is that no run started it.
		BuildResult result = runner(Map.of(), "runClientGameTest").buildAndFail();
		assertFalse(result.getOutput().contains("running the tests across"), result.getOutput());
		assertFalse(Files.exists(project.resolve("run/games")));
	}

	@Test
	void aTestRunThatIsWhatLastPassedIsntRunAgain() throws IOException {
		BuildResult first = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2").build();
		assertEquals(4, names(results()).size(), first.getOutput());
		BuildResult again = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2").build();
		assertEquals(TaskOutcome.SKIPPED, again.task(":runClientGameTest").getOutcome(), again.getOutput());
		assertTrue(again.getOutput().contains("isn't run again: nothing it's made of has changed since it passed"), again.getOutput());
		assertFalse(again.getOutput().contains("running the tests across"), "no game was started: " + again.getOutput());
		assertEquals(4, names(results()).size(), "and the results it left are still there");
		assertEquals(1, KeptRuns.all().size(), "one run was kept, the one that happened");

		// A test starts failing for a reason that's no part of the game: the run fails, and its pass is gone.
		runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2", "-PfakeFailing=b").buildAndFail();
		BuildResult fixed = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=2").build();
		assertEquals(TaskOutcome.SUCCESS, fixed.task(":runClientGameTest").getOutcome(), "it has no pass to go by, so it runs: " + fixed.getOutput());

		// A run of only what failed last time is never a pass of the whole, and is never left unrun.
		BuildResult only = runner(Map.of(), "runClientGameTest", "-Pspawnproof.onlyFailures").build();
		assertEquals(TaskOutcome.SUCCESS, only.task(":runClientGameTest").getOutcome(), only.getOutput());
		assertTrue(only.getOutput().contains("Nothing failed in the last run"), only.getOutput());
	}

	@Test
	void aGameThatStopsMakingProgressIsStoppedByTheRunAndTheRestCarryOn() throws IOException {
		Files.writeString(home.resolve("config/config.properties"), "slots=2\ndisplay=none\nhangSeconds=2\n");
		// The game hangs in b, for two minutes if it's left to. Nobody stops it: the run sees for itself.
		BuildResult result = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=1", "-PfakeStuck=b").buildAndFail();
		Map<String, Object> r = results();
		assertEquals(List.of("a", "b", "c", "d"), names(r), result.getOutput());
		Map<String, Map<String, Object>> tests = new LinkedHashMap<>();
		for (Map<String, Object> t : Json.list(r, "tests")) tests.put(Json.str(t, "name"), t);
		assertEquals("passed", tests.get("a").get("status"), tests.toString());
		assertEquals("error", tests.get("b").get("status"), tests.toString());
		assertEquals("passed", tests.get("c").get("status"), "a game in its place ran the rest: " + tests);
		assertEquals("passed", tests.get("d").get("status"), tests.toString());

		Path kept;
		try (var hangs = Files.list(home.resolve("state/hangs"))) {
			kept = hangs.findFirst().orElseThrow();
		}
		String why = Json.str(Json.obj(tests.get("b"), "error"), "message");
		assertTrue(why.startsWith("game 1 stopped making progress: it used no processor time and wrote nothing for"), why);
		assertTrue(why.contains("are kept in " + kept), "the test's own result says where to look: " + why);
		assertTrue(result.getOutput().contains("game 1 stopped making progress"), result.getOutput());

		Map<String, Object> record = Json.parseObject(Files.readString(kept.resolve("hang.json")));
		assertEquals(":runClientGameTest (game 1)", record.get("task"));
		String threads = Files.readString(kept.resolve(Json.str(Json.list(record, "processes").get(0), "threads")));
		assertTrue(threads.contains("FakeGame.main"), "the thread dump shows where the game was stuck: " + threads);
		assertTrue(Files.readString(kept.resolve("console.txt")).contains("[spawnproof] b: started"), "and the last it said");
	}

	@Test
	@EnabledOnOs(value = OS.WINDOWS, disabledReason = "elsewhere the task's process is the run itself, which hears that it's being stopped")
	void theGamesStopWithTheTasksOwnProcess() throws Exception {
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<BuildResult> build = pool.submit(() -> runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=1", "-PfakeStuck=a").buildAndFail());
			Path stuck = project.resolve("run/games/1/stuck.txt");
			long deadline = System.currentTimeMillis() + 90_000;
			while ((!Files.exists(stuck) || Files.size(stuck) == 0) && System.currentTimeMillis() < deadline) Thread.sleep(100);
			ProcessHandle game = ProcessHandle.of(Long.parseLong(Files.readString(stuck))).orElseThrow();
			ProcessHandle run = game.parent().orElseThrow();
			run.parent().orElseThrow().destroyForcibly();
			try {
				game.onExit().get(15, TimeUnit.SECONDS);
			} catch (TimeoutException e) {
				game.destroyForcibly();
				run.destroyForcibly();
				fail("the game was left running after its task was stopped");
			}
			build.get(60, TimeUnit.SECONDS);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void theGamesAreOnTheHiddenDesktopAndStillWatched() throws Exception {
		Files.writeString(home.resolve("config/config.properties"), "slots=2\nhangSeconds=2\n");
		BuildResult result = runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=1", "-PfakeStuck=b",
			"-PfakeWhere=" + HiddenDesktop.program()).buildAndFail();
		assertEquals(HiddenDesktop.NAME, Files.readString(project.resolve("run/games/1/where.txt")).strip(), result.getOutput());
		assertTrue(result.getOutput().contains("game 1 stopped making progress"), result.getOutput());
		try (var hangs = Files.walk(home.resolve("state/hangs"))) {
			Path threads = hangs.filter(f -> f.getFileName().toString().startsWith("threads-")).findFirst().orElseThrow();
			assertTrue(Files.readString(threads).contains("FakeGame.main"), "the thread dump is the game's");
		}
	}

	@Test
	void aStuckGameIsStoppedFromTheQueueAndTheRunCarriesOn() throws Exception {
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<BuildResult> build = pool.submit(() -> runner(Map.of(), "runClientGameTest", "-Pspawnproof.games=1", "-PfakeStuck=b").buildAndFail());
			Path stuck = project.resolve("run/games/1/stuck.txt");
			long deadline = System.currentTimeMillis() + 90_000;
			while (!Files.exists(stuck) && System.currentTimeMillis() < deadline) Thread.sleep(100);
			assertTrue(Files.exists(stuck), "the game got to the test that hangs");
			List<Map<String, Object>> running = Json.list(Client.call(Map.of("type", "status"), false), "running");
			assertEquals(1, running.size(), running.toString());
			Client.call(Map.of("type", "stop-game", "id", Json.num(running.get(0), "id", -1), "by", "the dashboard"), false);

			BuildResult result = build.get(60, TimeUnit.SECONDS);
			Map<String, Object> r = results();
			assertEquals(List.of("a", "b", "c", "d"), names(r), result.getOutput());
			Map<String, String> statuses = new LinkedHashMap<>();
			for (Map<String, Object> t : Json.list(r, "tests")) statuses.put(Json.str(t, "name"), Json.str(t, "status"));
			assertEquals("passed", statuses.get("a"), statuses.toString());
			assertNotEquals("passed", statuses.get("b"), statuses.toString());
			assertEquals("passed", statuses.get("c"), "a game in its place ran the rest: " + statuses);
			assertEquals("passed", statuses.get("d"), statuses.toString());
			String text = Files.readString(project.resolve("run/spawnproof/results.json"));
			assertTrue(text.contains("stopped from the dashboard"), "the results say why b didn't finish: " + text);
			assertTrue(result.getOutput().contains("game 1 stopped from the dashboard"), result.getOutput());
		} finally {
			pool.shutdownNow();
		}
	}
}
