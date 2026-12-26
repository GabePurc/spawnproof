package io.github.gabepurc.spawnproof.gradle;

import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import io.github.gabepurc.spawnproof.HiddenDesktop;
import io.github.gabepurc.spawnproof.Json;
import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.StoppedDaemon;
import io.github.gabepurc.spawnproof.cli.Main;
import io.github.gabepurc.spawnproof.client.Client;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real builds against a real daemon, in a home of their own (SPAWNPROOF_HOME) so the machine's queue is left alone. */
class QueueFunctionalTest {
	@TempDir
	Path temp;
	private Path home;

	@BeforeEach
	void setUp() throws IOException {
		home = temp.resolve("home");
		Files.createDirectories(home.resolve("config"));
		Files.writeString(home.resolve("config/config.properties"), "slots=1\ndisplay=none\n");
		System.setProperty("spawnproof.home", home.toString());
	}

	@AfterEach
	void tearDown() throws Exception {
		StoppedDaemon.in(home);
		System.clearProperty("spawnproof.home");
	}

	/** A mod build whose runClientGameTest "game" notes when it ran, and on what display. */
	private Path project(String name, boolean settingsPlugin) throws IOException {
		return project(name, settingsPlugin, 2000, "");
	}

	private Path project(String name, boolean settingsPlugin, long gameMs, String taskLines) throws IOException {
		Path dir = temp.resolve(name);
		Files.createDirectories(dir.resolve("src/main/java"));
		Files.writeString(dir.resolve("settings.gradle"),
			(settingsPlugin ? "plugins { id 'io.github.gabepurc.spawnproof' }\n" : "") + "rootProject.name = '" + name + "'\n");
		Files.writeString(dir.resolve("build.gradle"), String.join("\n",
			"plugins {",
			"\tid 'java'",
			settingsPlugin ? "" : "\tid 'io.github.gabepurc.spawnproof'",
			"}",
			"tasks.register('runClientGameTest', JavaExec) {",
			"\tclasspath = sourceSets.main.runtimeClasspath",
			"\tmainClass = 'FakeGame'",
			"\targs file('ran.txt').absolutePath",
			taskLines,
			"}",
			""));
		Files.writeString(dir.resolve("src/main/java/FakeGame.java"), String.join("\n",
			"public class FakeGame {",
			"\tpublic static void main(String[] args) throws Exception {",
			"\t\tlong start = System.currentTimeMillis();",
			"\t\tThread.sleep(" + gameMs + ");",
			"\t\tjava.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), start + \" \" + System.currentTimeMillis() + \" \" + System.getenv(\"DISPLAY\"));",
			"\t}",
			"}",
			""));
		return dir;
	}

	/**
	 * A mod build with a production client run, as Loom has them: a task that isn't a JavaExec and takes no environment, only
	 * a java launcher. The stand-in (in buildSrc, under Loom's own class name, which is how the plugin knows one) says which
	 * java it starts its "game" with.
	 */
	private Path productionRunProject(String name, String taskLines) throws IOException {
		Path dir = project(name, true, 0, "");
		Path loom = dir.resolve("buildSrc/src/main/java/net/fabricmc/loom/task/prod");
		Files.createDirectories(loom);
		Files.writeString(dir.resolve("buildSrc/build.gradle"), "plugins { id 'java' }\ndependencies { implementation gradleApi() }\n");
		Files.writeString(loom.resolve("ClientProductionRunTask.java"), String.join("\n",
			"package net.fabricmc.loom.task.prod;",
			"",
			"import org.gradle.api.DefaultTask;",
			"import org.gradle.api.file.ConfigurableFileCollection;",
			"import org.gradle.api.plugins.JavaPluginExtension;",
			"import org.gradle.api.provider.ListProperty;",
			"import org.gradle.api.provider.Property;",
			"import org.gradle.api.tasks.*;",
			"import org.gradle.jvm.toolchain.JavaLauncher;",
			"import org.gradle.jvm.toolchain.JavaToolchainService;",
			"import org.gradle.process.ExecOperations;",
			"",
			"import javax.inject.Inject;",
			"",
			"public abstract class ClientProductionRunTask extends DefaultTask {",
			"\t@Nested public abstract Property<JavaLauncher> getJavaLauncher();",
			"\t@Input public abstract ListProperty<String> getJvmArgs();",
			"\t@Classpath public abstract ConfigurableFileCollection getClasspath();",
			"\t@Input public abstract Property<String> getRanFile();",
			"\t@Inject protected abstract ExecOperations getExecOperations();",
			"\t@Inject protected abstract JavaToolchainService getJavaToolchainService();",
			"",
			"\tpublic ClientProductionRunTask() {",
			"\t\tJavaPluginExtension java = getProject().getExtensions().getByType(JavaPluginExtension.class);",
			"\t\tgetJavaLauncher().convention(getJavaToolchainService().launcherFor(java.getToolchain()));",
			"\t}",
			"",
			"\t@TaskAction",
			"\tpublic void run() {",
			"\t\tgetLogger().lifecycle(\"game java: \" + getJavaLauncher().get().getExecutablePath());",
			"\t\tgetExecOperations().exec(spec -> {",
			"\t\t\tspec.commandLine(getJavaLauncher().get().getExecutablePath());",
			"\t\t\tspec.args(getJvmArgs().get());",
			"\t\t\tspec.args(\"-cp\", getClasspath().getAsPath(), \"FakeGame\", getRanFile().get());",
			"\t\t});",
			"\t}",
			"}",
			""));
		Files.writeString(dir.resolve("build.gradle"), String.join("\n",
			"",
			"tasks.register('auditClientMixins', net.fabricmc.loom.task.prod.ClientProductionRunTask) {",
			"\tclasspath.from(sourceSets.main.runtimeClasspath)",
			"\tranFile = file('ran.txt').absolutePath",
			taskLines,
			"}",
			""), StandardOpenOption.APPEND);
		return dir;
	}

	/** The java the stand-in production run started its game with. */
	private static String gameJava(BuildResult result) {
		return result.getOutput().lines().filter(l -> l.startsWith("game java: ")).map(l -> l.substring("game java: ".length())).findFirst()
			.orElseThrow(() -> new AssertionError("no game ran:\n" + result.getOutput()));
	}

	/** A build that picks the java its production game runs on, as a mod does to run each Minecraft version on its own Java. */
	private static final String OWN_LAUNCHER =
		"\tjavaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(" + Runtime.version().feature() + ") }";

	private GradleRunner runner(Path dir, Map<String, String> extraEnv, String... args) {
		Map<String, String> env = new HashMap<>(System.getenv());
		env.remove("CI");
		env.put("SPAWNPROOF_HOME", home.toString());
		env.putAll(extraEnv);
		return GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath().withEnvironment(env).withArguments(args).forwardOutput();
	}

	/** The history, once it has n games: a game's slot is let go just after its build returns. */
	private List<String> history(int n) throws Exception {
		Path file = home.resolve("state/history.jsonl");
		long deadline = System.currentTimeMillis() + 10_000;
		List<String> lines = List.of();
		while (System.currentTimeMillis() < deadline) {
			lines = Files.exists(file) ? Files.readAllLines(file) : List.of();
			if (lines.size() >= n) return lines;
			Thread.sleep(50);
		}
		return lines;
	}

	private static long[] ran(Path dir) throws IOException {
		String[] parts = Files.readString(dir.resolve("ran.txt")).trim().split(" ");
		return new long[] {Long.parseLong(parts[0]), Long.parseLong(parts[1])};
	}

	@Test
	void gamesFromTwoBuildsNeverOverlap() throws Exception {
		Path a = project("mod-a", true);
		Path b = project("mod-b", false);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			List<Future<BuildResult>> builds = new ArrayList<>();
			for (Path dir : List.of(a, b)) builds.add(pool.submit(() -> runner(dir, Map.of(), "runClientGameTest", "--stacktrace").build()));
			String output = builds.get(0).get().getOutput() + builds.get(1).get().getOutput();
			long[] first = ran(a);
			long[] second = ran(b);
			assertTrue(first[1] <= second[0] || second[1] <= first[0],
				"the games overlapped: " + first[0] + "-" + first[1] + " and " + second[0] + "-" + second[1] + "\n" + output);
		} finally {
			pool.shutdownNow();
		}
		List<String> history = history(2);
		assertEquals(2, history.size(), "each game is in the history: " + history);
		assertTrue(history.get(0).contains("runClientGameTest"));
	}

	@Test
	void statusShowsTheQueue() throws Exception {
		Path a = project("mod-a", true);
		runner(a, Map.of(), "runClientGameTest").build();
		history(1);
		BuildResult status = runner(a, Map.of(), "spawnproofStatus", "-q").build();
		assertTrue(status.getOutput().contains("Spawnproof"), status.getOutput());
		assertTrue(status.getOutput().contains("Recently"), status.getOutput());
		assertTrue(status.getOutput().contains("mod-a :runClientGameTest"), status.getOutput());
	}

	@Test
	void onCiGamesRunDirectly() throws IOException {
		Path a = project("mod-a", true);
		runner(a, Map.of("CI", "true"), "runClientGameTest").build();
		assertTrue(Files.exists(a.resolve("ran.txt")));
		assertFalse(Files.exists(Dirs.socket()), "no daemon was started");
	}

	@Test
	void worksWithTheConfigurationCache() throws Exception {
		Path a = project("mod-a", true);
		// (Asked for both times: the second is what just passed, and would be left unrun.)
		runner(a, Map.of(), "runClientGameTest", "--configuration-cache", "-Pspawnproof.rerun").build();
		Files.delete(a.resolve("ran.txt"));
		BuildResult again = runner(a, Map.of(), "runClientGameTest", "--configuration-cache", "-Pspawnproof.rerun").build();
		assertTrue(again.getOutput().contains("Reusing configuration cache"), again.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")));
		assertEquals(2, history(2).size(), "both runs queued");
	}

	@Test
	void waitingInLineDoesNotUseUpTheTimeout() throws Exception {
		Path a = project("mod-a", true, 1000, "\ttimeout = java.time.Duration.ofSeconds(4)");
		// Hold the only slot for 10 s: the task waits far longer than its whole 4 s timeout.
		Thread holder = new Thread(() -> {
			try (Client.Lease lease = Client.acquire(Map.of("project", "holder", "task", "hold", "hidden", false), m -> {})) {
				Thread.sleep(10_000);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
		holder.start();
		Thread.sleep(500);
		BuildResult result = runner(a, Map.of(), "runClientGameTest", "--configuration-cache").build();
		holder.join();
		assertTrue(result.getOutput().contains("next in line"), result.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")), "the game ran to the end");
	}

	/** A stand-in game that leaves a report in the folder it runs in, and fails while there's a file called broken there. */
	private static void gameWithAReport(Path project, String more) throws IOException {
		Files.writeString(project.resolve("src/main/java/FakeGame.java"), String.join("\n",
			"import java.nio.file.*;",
			"public class FakeGame {",
			"\tpublic static void main(String[] args) throws Exception {",
			"\t\tif (Files.exists(Path.of(\"broken\"))) System.exit(1);",
			"\t\t" + more,
			"\t\tFiles.writeString(Path.of(\"report.txt\"), \"every test passed\");",
			"\t\tFiles.writeString(Path.of(args[0]), \"ran\");",
			"\t}",
			"}",
			""));
	}

	private static TaskOutcome game(BuildResult build) {
		return build.task(":runClientGameTest").getOutcome();
	}

	@Test
	void aGameThatIsWhatLastPassedIsntRunAgainUntilSomethingItsMadeOfChanges() throws Exception {
		Path a = project("mod-a", true, 0, "");
		gameWithAReport(a, "");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()));
		Files.delete(a.resolve("ran.txt"));

		BuildResult again = runner(a, Map.of(), "runClientGameTest").build();
		assertEquals(TaskOutcome.SKIPPED, game(again), again.getOutput());
		assertTrue(again.getOutput().contains("Spawnproof: :runClientGameTest isn't run again: nothing it's made of has changed since it passed"),
			again.getOutput());
		assertTrue(again.getOutput().contains("(-Pspawnproof.rerun runs it anyway.)"), "and how to run it all the same: " + again.getOutput());
		assertFalse(Files.exists(a.resolve("ran.txt")), "no game ran");

		// Asked for, it runs; so does a game someone asked to see.
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest", "-Pspawnproof.rerun").build()));
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest", "-Pspawnproof.visible").build()));

		// The game's own code changes, though not what it does: it's no longer what passed.
		gameWithAReport(a, "System.out.println(\"a new line of the mod\");");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "what it's made of changed");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()), "and that's what passed now");

		// So does an argument, which here picks the game's tests.
		Files.writeString(a.resolve("build.gradle"), Files.readString(a.resolve("build.gradle"))
			+ "\ntasks.named('runClientGameTest') { systemProperty 'tests', findProperty('tests') ?: '' }\n");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest", "-Ptests=ride").build()), "other tests were asked for");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest", "-Ptests=ride").build()));
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "every test again isn't what last passed");
		assertEquals(6, history(6).size(), "six games ran, and three didn't");
	}

	/**
	 * A mod build whose test game is started as NeoForge's and Forge's build plugins start one: the task says what the game
	 * is made of in inputs of its own, and only puts that on the game's command line as the game starts. {@code task} is the
	 * stand-in for the plugin's task type, as Java in buildSrc.
	 */
	private Path projectWithItsOwnRun(List<String> task, String taskLines) throws IOException {
		Path dir = project("mod-a", true, 0, "");
		gameWithAReport(dir, "");
		Files.createDirectories(dir.resolve("buildSrc/src/main/java"));
		Files.writeString(dir.resolve("buildSrc/src/main/java/RunGame.java"), String.join("\n",
			"import org.gradle.api.file.*;",
			"import org.gradle.api.provider.*;",
			"import org.gradle.api.tasks.*;",
			"public abstract class RunGame extends JavaExec {",
			String.join("\n", task),
			"}",
			""));
		Files.writeString(dir.resolve("build.gradle"), String.join("\n",
			"plugins { id 'java' }",
			"tasks.register('runClientGameTest', RunGame) {",
			"\tmainClass = 'FakeGame'",
			"\targs file('ran.txt').absolutePath",
			taskLines,
			"}",
			""));
		return dir;
	}

	/** The game runs, then is left unrun, until a class of the mod changes. */
	private void aChangedClassRunsItAgain(Path mod, String... options) throws IOException {
		String[] args = Stream.concat(Stream.of("runClientGameTest"), Stream.of(options)).toArray(String[]::new);
		assertEquals(TaskOutcome.SUCCESS, game(runner(mod, Map.of(), args).build()));
		assertEquals(TaskOutcome.SKIPPED, game(runner(mod, Map.of(), args).build()), "nothing has changed");
		gameWithAReport(mod, "System.out.println(\"a new line of the mod\");");
		BuildResult changed = runner(mod, Map.of(), args).build();
		assertEquals(TaskOutcome.SUCCESS, game(changed), "a class of the mod changed");
		assertTrue(changed.getOutput().contains("a new line of the mod"), "and the changed class is what ran: " + changed.getOutput());
		assertEquals(TaskOutcome.SKIPPED, game(runner(mod, Map.of(), args).build()), "and that's what passed now");
	}

	/** As ModDevGradle's (NeoForge, and Forge 1.20.1): the classpath and the environment are only the game's once it starts. */
	private static final List<String> MOD_DEV_GRADLE = List.of(
		"\t@Classpath @InputFiles public abstract ConfigurableFileCollection getClasspathProvider();",
		"\t@Input public abstract MapProperty<String, String> getEnvironmentProperty();",
		"\t@Override public void exec() {",
		"\t\tgetEnvironment().putAll(getEnvironmentProperty().get());",
		"\t\tclasspath(getClasspathProvider());",
		"\t\tsuper.exec();",
		"\t}");

	@Test
	void aChangedClassRunsAGameStartedAsModDevGradleDoes() throws Exception {
		Path a = projectWithItsOwnRun(MOD_DEV_GRADLE, String.join("\n",
			"\tclasspathProvider.from(sourceSets.main.runtimeClasspath)",
			"\tenvironmentProperty.put('TESTS', providers.gradleProperty('tests').orElse('all'))"));
		aChangedClassRunsItAgain(a);
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest", "-Ptests=ride").build()), "its environment changed");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest", "-Ptests=ride").build()));
	}

	@Test
	void aChangedClassRunsSuchAGameWithTheConfigurationCacheToo() throws Exception {
		aChangedClassRunsItAgain(projectWithItsOwnRun(MOD_DEV_GRADLE, "\tclasspathProvider.from(sourceSets.main.runtimeClasspath)"),
			"--configuration-cache");
	}

	@Test
	void aChangedLibraryListedInAnArgumentFileRunsTheGame() throws Exception {
		// ModDevGradle's games read the paths of their libraries from a file, which is itself named in an argument file.
		Path a = projectWithItsOwnRun(MOD_DEV_GRADLE, String.join("\n",
			"\tclasspathProvider.from(sourceSets.main.runtimeClasspath)",
			"\tjvmArgs '@' + file('vm args.txt').absolutePath"));
		Path library = a.resolve("a library.jar");
		Files.writeString(library, "one");
		Files.writeString(a.resolve("libraries.txt"), library + "\n");
		Files.writeString(a.resolve("vm args.txt"), "# What the game is started with\n\"-DlegacyClassPath.file="
			+ a.resolve("libraries.txt").toString().replace("\\", "\\\\") + "\"\n");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()));
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()));
		Files.writeString(library, "two");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "the library changed, though not its name");
	}

	@Test
	void aChangedClassOrOptionRunsAGameStartedAsForgeGradleDoes() throws Exception {
		// The run's options are an object of their own, turned into the game's arguments as it starts.
		Path a = projectWithItsOwnRun(List.of(
			"\tpublic interface Options {",
			"\t\t@Input MapProperty<String, String> getSystemProperties();",
			"\t\t@InputFiles ConfigurableFileCollection getClasspath();",
			"\t}",
			"\t@Nested public abstract Options getOptions();",
			"\t@Override public void exec() {",
			"\t\tsetClasspath(getOptions().getClasspath());",
			"\t\tgetOptions().getSystemProperties().get().forEach(this::systemProperty);",
			"\t\tsuper.exec();",
			"\t}"), String.join("\n",
			"\toptions.classpath.from(sourceSets.main.runtimeClasspath)",
			"\toptions.systemProperties.put('tests', providers.gradleProperty('tests').orElse('all'))"));
		aChangedClassRunsItAgain(a);
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest", "-Ptests=ride").build()), "other tests were asked for");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest", "-Ptests=ride").build()));
	}

	@Test
	void aGameThatFailedRunsAgainThoughItsWhatOncePassed() throws Exception {
		Path a = project("mod-a", true, 0, "");
		gameWithAReport(a, "");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()));
		// It fails for a reason that's no part of what it's made of: a flaky test, a full disk.
		Files.writeString(a.resolve("broken"), "");
		assertEquals(TaskOutcome.FAILED, game(runner(a, Map.of(), "runClientGameTest", "-Pspawnproof.rerun").buildAndFail()));
		Files.delete(a.resolve("broken"));
		BuildResult after = runner(a, Map.of(), "runClientGameTest").build();
		assertEquals(TaskOutcome.SUCCESS, game(after), "its last run failed, so it has no pass to go by: " + after.getOutput());
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()), "until it passes again");
	}

	@Test
	void turnedOffForTheMachineEveryGameRuns() throws Exception {
		Files.writeString(home.resolve("config/config.properties"), "slots=1\ndisplay=none\nskipUnchanged=false\n");
		Path a = project("mod-a", true, 0, "");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()));
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()));
	}

	@Test
	void aRunFolderThatIsntAsThePassLeftItMeansTheGameRuns() throws Exception {
		Path a = project("mod-a", true, 0, "\tworkingDir = file('run')\n\tdoFirst { file('run').mkdirs() }");
		gameWithAReport(a, "");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()));
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()), "its folder is as it left it");
		assertTrue(Files.exists(a.resolve("run/report.txt")), "with the report the build may go on to read");

		Files.delete(a.resolve("run/report.txt"));
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "the report is gone, so there's nothing to reuse");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()));

		// Someone changes a setting the game reads from its folder.
		Files.writeString(a.resolve("run/options.txt"), "fov:90\n");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "the game would start from somewhere else");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()));
	}

	@Test
	void aBuildThatClearsTheRunFolderFirstIsLeftUnrunOnceThatsKnown() throws Exception {
		// As Loom's client game tests do: the folder is emptied before every game, so it's never as the last one left it.
		Path a = project("mod-a", true, 0, "\tworkingDir = file('run')\n\tdependsOn 'clearRun'\n\tdoFirst { file('run').mkdirs() }");
		Files.writeString(a.resolve("build.gradle"), Files.readString(a.resolve("build.gradle")) + "\ntasks.register('clearRun', Delete) { delete file('run') }\n");
		gameWithAReport(a, "");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "the first run says where the game runs");
		assertEquals(TaskOutcome.SUCCESS, game(runner(a, Map.of(), "runClientGameTest").build()), "the second, how that folder stands as a game starts");
		BuildResult third = runner(a, Map.of(), "runClientGameTest").build();
		assertEquals(TaskOutcome.SKIPPED, game(third), "and the third would start just where the second did: " + third.getOutput());
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()));
		Files.writeString(a.resolve("broken"), "");
		assertEquals(TaskOutcome.SKIPPED, game(runner(a, Map.of(), "runClientGameTest").build()), "nothing the game is made of, or starts from, changed");
	}

	/** What {@code spawnproof status} prints. */
	private static String status() {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Main.run(new String[] {"status"}, new PrintStream(out), new PrintStream(new ByteArrayOutputStream()));
		return out.toString();
	}

	/** The first folder kept of a hung game, once there is one. */
	private Path hang() throws IOException {
		try (var kept = Files.list(home.resolve("state/hangs"))) {
			return kept.findFirst().orElseThrow();
		}
	}

	@Test
	void aGameThatStopsMakingProgressIsStoppedAndWhatItWasDoingIsKept() throws Exception {
		Files.writeString(home.resolve("config/config.properties"), "slots=1\ndisplay=none\nhangSeconds=2\n");
		// The game says a word and then does nothing for a minute, as one frozen while it starts would.
		Path a = project("mod-a", true, 60_000, "");
		Files.writeString(a.resolve("src/main/java/FakeGame.java"), String.join("\n",
			"public class FakeGame {",
			"\tpublic static void main(String[] args) throws Exception {",
			"\t\tSystem.out.println(\"opening the window\");",
			"\t\tThread.sleep(60_000);",
			"\t\tjava.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), \"finished\");",
			"\t}",
			"}",
			""));
		long start = System.currentTimeMillis();
		BuildResult result = runner(a, Map.of(), "runClientGameTest").buildAndFail();
		assertTrue(System.currentTimeMillis() - start < 40_000, "stopped well before the game's 60 s");
		assertFalse(Files.exists(a.resolve("ran.txt")), "the game didn't finish");
		assertTrue(result.getOutput().contains(":runClientGameTest's game stopped making progress: it used no processor time and wrote nothing for"),
			result.getOutput());

		Path kept = hang();
		assertTrue(result.getOutput().contains("are kept in " + kept), "the build says where to look: " + result.getOutput());
		Map<String, Object> record = Json.parseObject(Files.readString(kept.resolve("hang.json")));
		assertEquals(":runClientGameTest", record.get("task"));
		assertEquals("mod-a", record.get("project"));
		Map<String, Object> jvm = Json.list(record, "processes").get(0);
		String threads = Files.readString(kept.resolve(Json.str(jvm, "threads")));
		assertTrue(threads.contains("FakeGame.main"), "the thread dump shows where the game was stuck: " + threads);
		assertTrue(Files.readString(kept.resolve("console.txt")).contains("opening the window"), "and the last it said");

		assertEquals(kept.toString(), Json.parseObject(history(1).get(0)).get("hung"), "the queue's record of the game says it hung");
		assertTrue(status().contains("it hung, and was stopped (see " + kept + ")"), status());
	}

	@Test
	void aSlowGameThatKeepsWorkingIsLeftToFinish() throws Exception {
		Files.writeString(home.resolve("config/config.properties"), "slots=1\ndisplay=none\nhangSeconds=2\n");
		// Six seconds of work without a word: three times what the watch waits, but not for a moment idle.
		Path a = project("mod-a", true, 0, "");
		Files.writeString(a.resolve("src/main/java/FakeGame.java"), String.join("\n",
			"public class FakeGame {",
			"\tpublic static void main(String[] args) throws Exception {",
			"\t\tlong until = System.nanoTime() + 6_000_000_000L;",
			"\t\tlong turns = 0;",
			"\t\twhile (System.nanoTime() < until) turns++;",
			"\t\tjava.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), \"finished after \" + turns);",
			"\t}",
			"}",
			""));
		BuildResult result = runner(a, Map.of(), "runClientGameTest").build();
		assertTrue(Files.exists(a.resolve("ran.txt")), "the game finished: " + result.getOutput());
		assertFalse(Files.exists(home.resolve("state/hangs")), "nothing was taken for a hang");
	}

	@Test
	void aGameBeingDebuggedIsLeftAlone() throws Exception {
		Files.writeString(home.resolve("config/config.properties"), "slots=1\ndisplay=none\nhangSeconds=2\n");
		// Stopped at a breakpoint a game looks just like a hung one, so one that a debugger can attach to isn't judged.
		Path a = project("mod-a", true, 6_000, "\tjvmArgs '-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0'");
		BuildResult result = runner(a, Map.of(), "runClientGameTest").build();
		assertTrue(Files.exists(a.resolve("ran.txt")), "the game finished: " + result.getOutput());
		assertFalse(Files.exists(home.resolve("state/hangs")), "nothing was taken for a hang");
	}

	@Test
	void theTimeoutStillStopsAGameThatRunsTooLong() throws Exception {
		Path a = project("mod-a", true, 60_000, "\ttimeout = java.time.Duration.ofSeconds(3)");
		long start = System.currentTimeMillis();
		BuildResult result = runner(a, Map.of(), "runClientGameTest").buildAndFail();
		assertTrue(System.currentTimeMillis() - start < 40_000, "stopped well before the game's 60 s");
		assertTrue(result.getOutput().contains("ran past its timeout"), result.getOutput());
		assertFalse(Files.exists(a.resolve("ran.txt")), "the game didn't finish");
	}

	@Test
	void aNewDaemonWaitsForTheOldOneToLetGo() throws Exception {
		// As a replaced daemon does on its way out: it no longer answers, but it holds the lock until it's gone.
		Files.createDirectories(home.resolve("state"));
		try (FileChannel file = FileChannel.open(home.resolve("state/daemon.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
			FileLock old = file.lock();
			Thread letGo = new Thread(() -> {
				try {
					Thread.sleep(3_000);
					old.release();
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			});
			letGo.start();
			try (Client.Connection c = Client.connect(true)) {
				assertEquals(io.github.gabepurc.spawnproof.Version.VERSION, c.version, "the new daemon took over");
			}
			letGo.join();
		}
		Map<String, Object> status = Client.call(Map.of("type", "status"), false);
		assertTrue(status.containsKey("running"), status.toString());
	}

	@Test
	void runQueuesAnyCommand() throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		PrintStream print = new PrintStream(out, true, StandardCharsets.UTF_8);
		int code = Main.run(new String[] {"run", "--label", "by hand", "--", "sh", "-c", "test -n \"$SPAWNPROOF_LEASE\""}, print, print);
		assertEquals(0, code, out.toString(StandardCharsets.UTF_8));
		assertTrue(String.join("\n", history(1)).contains("by hand"));
	}

	@Test
	@DisabledOnOs(OS.MAC)
	void aProductionRunStartsThroughTheHidingScript() throws Exception {
		Path a = productionRunProject("mod-a", "");
		BuildResult result = runner(a, Map.of(), "auditClientMixins").build();
		assertTrue(gameJava(result).startsWith(home.resolve("state/launchers").toString()), result.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")), "the script ran the real java");
		assertTrue(String.join("\n", history(1)).contains("\"hidden\":true"), history(1).toString());
	}

	@Test
	@DisabledOnOs(OS.MAC)
	void aProductionRunWithItsOwnLauncherIsHiddenToo() throws Exception {
		Path a = productionRunProject("mod-a", OWN_LAUNCHER);
		BuildResult result = runner(a, Map.of(), "auditClientMixins", "--configuration-cache").build();
		assertTrue(gameJava(result).startsWith(home.resolve("state/launchers").toString()), result.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")), "the script ran the real java");
		Files.delete(a.resolve("ran.txt"));
		BuildResult again = runner(a, Map.of(), "auditClientMixins", "--configuration-cache").build();
		assertTrue(again.getOutput().contains("Reusing configuration cache"), again.getOutput());
		assertTrue(gameJava(again).startsWith(home.resolve("state/launchers").toString()), again.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")), "the script ran the real java");
	}

	@Test
	@DisabledOnOs(OS.MAC)
	void aVisibleProductionRunKeepsItsOwnJava() throws Exception {
		Path a = productionRunProject("mod-a", OWN_LAUNCHER);
		BuildResult result = runner(a, Map.of(), "auditClientMixins", "-Pspawnproof.visible").build();
		assertFalse(gameJava(result).startsWith(home.toString()), result.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")));
	}

	@Test
	@DisabledOnOs(OS.MAC)
	void aProductionRunThatCantBeHiddenSaysSo() throws Exception {
		Path a = productionRunProject("mod-a", OWN_LAUNCHER + "\n\tjavaLauncher.disallowChanges()");
		BuildResult result = runner(a, Map.of(), "auditClientMixins").build();
		assertTrue(result.getOutput().contains("couldn't put :auditClientMixins on the hidden display"), result.getOutput());
		assertFalse(gameJava(result).startsWith(home.toString()), result.getOutput());
		assertTrue(Files.exists(a.resolve("ran.txt")), "the game still ran");
		assertTrue(String.join("\n", history(1)).contains("\"hidden\":false"), history(1).toString());
	}

	/** A mod build whose "game" notes the desktop it's on, by way of the program that puts games on one. */
	private Path desktopProject(String taskLines) throws IOException {
		Files.writeString(home.resolve("config/config.properties"), "slots=1\n");
		Path a = project("mod-a", true, 0, "\targs '" + HiddenDesktop.program().toString().replace('\\', '/') + "'\n" + taskLines);
		Files.writeString(a.resolve("src/main/java/FakeGame.java"), String.join("\n",
			"public class FakeGame {",
			"\tpublic static void main(String[] args) throws Exception {",
			"\t\tnew ProcessBuilder(args[1], \"--check\").redirectOutput(new java.io.File(args[0])).start().waitFor();",
			"\t}",
			"}",
			""));
		return a;
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void aTestGameIsOnTheHiddenDesktop() throws Exception {
		Path a = desktopProject("");
		for (int i = 0; i < 2; i++) {
			BuildResult result = runner(a, Map.of(), "runClientGameTest", "--configuration-cache", "-Pspawnproof.rerun").build();
			assertEquals(HiddenDesktop.NAME, Files.readString(a.resolve("ran.txt")).strip(), result.getOutput());
			assertEquals(i > 0, result.getOutput().contains("Reusing configuration cache"), result.getOutput());
			Files.delete(a.resolve("ran.txt"));
		}
		assertTrue(status().contains("hidden display " + HiddenDesktop.NAME), status());
		runner(a, Map.of(), "runClientGameTest", "-Pspawnproof.visible").build();
		assertNotEquals(HiddenDesktop.NAME, Files.readString(a.resolve("ran.txt")).strip());
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void aGameWhoseJavaIsSetAnotherWayIsHiddenToo() throws Exception {
		String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString().replace('\\', '/');
		Path a = desktopProject("\texecutable = '" + java + "'");
		BuildResult result = runner(a, Map.of(), "runClientGameTest").build();
		assertEquals(HiddenDesktop.NAME, Files.readString(a.resolve("ran.txt")).strip(), result.getOutput());
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void aHiddenGameThatHangsIsStoppedAndExplained() throws Exception {
		Path a = desktopProject("");
		Files.writeString(home.resolve("config/config.properties"), "slots=1\nhangSeconds=2\n");
		Path game = a.resolve("src/main/java/FakeGame.java");
		Files.writeString(game, Files.readString(game).replace("waitFor();", "waitFor();\nThread.sleep(60_000);"));
		BuildResult result = runner(a, Map.of(), "runClientGameTest").buildAndFail();
		assertTrue(result.getOutput().contains("game stopped making progress"), result.getOutput());
		List<Map<String, Object>> processes = Json.list(Json.parseObject(Files.readString(hang().resolve("hang.json"))), "processes");
		assertEquals(1, processes.size(), "only the game itself: " + processes);
		assertTrue(Files.readString(hang().resolve(Json.str(processes.get(0), "threads"))).contains("FakeGame.main"), "its own threads");
		long pid = Json.num(processes.get(0), "pid", -1);
		assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "the game was left running");
	}

	@Test
	void theQueueIsPausedAndSetOverTheSocket() throws Exception {
		Client.call(Map.of("type", "pause"), true);
		assertEquals(Boolean.TRUE, Client.call(Map.of("type", "status"), false).get("paused"));
		Client.call(Map.of("type", "resume"), false);
		assertEquals(Boolean.FALSE, Client.call(Map.of("type", "status"), false).get("paused"));

		Client.call(Map.of("type", "set", "key", "slots", "value", "3"), false);
		assertEquals(3L, Json.num(Client.call(Map.of("type", "status"), false), "slots", -1));
		assertTrue(Files.readString(home.resolve("config/config.properties")).contains("slots=3"), "and it's kept for next time");
		assertThrows(IOException.class, () -> Client.call(Map.of("type", "set", "key", "slots", "value", "none"), false));
	}

	@Test
	void aRunningGameIsToldToStop() throws Exception {
		CompletableFuture<String> told = new CompletableFuture<>();
		try (Client.Lease lease = Client.acquire(Map.of("project", "mod", "task", "game", "hidden", false), m -> {}, told::complete)) {
			Map<String, Object> status = Client.call(Map.of("type", "status"), false);
			assertEquals(Boolean.TRUE, Json.list(status, "running").get(0).get("stoppable"), status.toString());
			Map<String, Object> reply = Client.call(Map.of("type", "stop-game", "id", lease.id, "by", "the dashboard"), false);
			assertTrue(Json.str(reply, "message").contains("Stopping game #" + lease.id), reply.toString());
			assertEquals("stopped from the dashboard", told.get(10, TimeUnit.SECONDS));
		}
		// A build with a Spawnproof from before this: its game holds a slot, but doesn't listen.
		try (Client.Lease old = Client.acquire(Map.of("project", "mod", "task", "game", "hidden", false), m -> {})) {
			IOException e = assertThrows(IOException.class, () -> Client.call(Map.of("type", "stop-game", "id", old.id), false));
			assertTrue(e.getMessage().contains("older Spawnproof"), e.getMessage());
		}
		IOException gone = assertThrows(IOException.class, () -> Client.call(Map.of("type", "stop-game", "id", 999), false));
		assertTrue(gone.getMessage().contains("isn't running"), gone.getMessage());
	}

	@Test
	void stoppingAGameFromTheQueueStopsItsBuild() throws Exception {
		Path a = project("mod-a", true, 60_000, "");
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<BuildResult> build = pool.submit(() -> runner(a, Map.of(), "runClientGameTest").buildAndFail());
			long deadline = System.currentTimeMillis() + 60_000;
			List<Map<String, Object>> running = List.of();
			while (running.isEmpty() && System.currentTimeMillis() < deadline) {
				Thread.sleep(100);
				try {
					running = Json.list(Client.call(Map.of("type", "status"), false), "running");
				} catch (IOException notUpYet) {
					// The build starts the daemon.
				}
			}
			assertEquals(1, running.size(), "the game is running");
			// (A moment for the game itself to start: the slot comes just before it.)
			Thread.sleep(1500);
			long asked = System.currentTimeMillis();
			Client.call(Map.of("type", "stop-game", "id", Json.num(running.get(0), "id", -1), "by", "the dashboard"), false);
			BuildResult result = build.get(40, TimeUnit.SECONDS);
			assertTrue(System.currentTimeMillis() - asked < 40_000, "stopped well before the game's 60 s");
			assertTrue(result.getOutput().contains(":runClientGameTest was stopped from the dashboard"), result.getOutput());
			assertFalse(Files.exists(a.resolve("ran.txt")), "the game didn't finish");
		} finally {
			pool.shutdownNow();
		}
		assertEquals(1, history(1).size(), "its slot came free");
	}
}
