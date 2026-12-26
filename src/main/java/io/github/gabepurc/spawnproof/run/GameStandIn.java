package io.github.gabepurc.spawnproof.run;

/**
 * What stands in for a test game on Windows, when its tests are split across games. Elsewhere a script takes the place of
 * the game's java. Windows only starts real programs, so there the game's own java is started, with this as a Java agent,
 * which runs before anything of the game's does. It starts the test run ({@link TestRun}), waits for it, and ends with its
 * exit code, so this JVM never gets to the game.
 *
 * <p>It's alone in a jar of its own ({@code StandInJar}, in the plugin), so it uses nothing else of Spawnproof's.
 */
public final class GameStandIn {
	/** The java the test run is started with, and Spawnproof's classes for it: environment variables the build sets. */
	public static final String JAVA = "SPAWNPROOF_RUN_JAVA";
	public static final String CLASSPATH = "SPAWNPROOF_RUN_CLASSPATH";
	/** The jar it's in, by which the run knows this agent on the game's command line, to leave it out. */
	public static final String JAR = "spawnproof-stand-in.jar";
	/** Tells the run to take the game's command from the process that started it, which is the stand-in. */
	static final String FOR_PARENT = "--for-parent";

	private GameStandIn() {}

	public static void premain(String args) {
		String java = System.getenv(JAVA);
		String classpath = System.getenv(CLASSPATH);
		// Not a test run (or one of its own games, which it starts without these): the game goes ahead.
		if (java == null || classpath == null) return;
		int code = 1;
		try {
			code = new ProcessBuilder(java, "-Xmx128m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp", classpath,
				"io.github.gabepurc.spawnproof.run.TestRun", FOR_PARENT).inheritIO().start().waitFor();
		} catch (Exception e) {
			System.out.println("[spawnproof] couldn't start the test run: " + e);
		}
		System.out.flush();
		// (Halted, not exited: what the game would do on its way out isn't wanted.)
		Runtime.getRuntime().halt(code);
	}
}
