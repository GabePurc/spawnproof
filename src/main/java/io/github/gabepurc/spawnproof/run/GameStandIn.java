package io.github.gabepurc.spawnproof.run;

import java.util.List;

/**
 * What stands in for a test game on Windows. Elsewhere a script takes the place of the game's java, or its environment says
 * where to draw. Windows only starts real programs, and only what starts a program can put it on another desktop. So there
 * the game's own java is started, with this as a Java agent, which runs before anything of the game's does. It starts what
 * takes the game's place, waits for it, and ends with its exit code, so this JVM never gets to the game. That's either:
 * <ul>
 * <li>the test run ({@link TestRun}), when the game's tests are split across games;
 * <li>the same game again on the hidden desktop ({@code HiddenDesktop}).
 * </ul>
 *
 * <p>It's alone in a jar of its own ({@code StandInJar}, in the plugin), so it uses nothing else of Spawnproof's.
 */
public final class GameStandIn {
	/** The java the test run is started with, and Spawnproof's classes for it: environment variables the build sets. */
	public static final String JAVA = "SPAWNPROOF_RUN_JAVA";
	public static final String CLASSPATH = "SPAWNPROOF_RUN_CLASSPATH";
	/** Or the program that puts the game on the hidden desktop, and that desktop's name. */
	public static final String HIDER = "SPAWNPROOF_HIDER";
	public static final String DESKTOP = "SPAWNPROOF_DESKTOP";
	/** The jar it's in, which is how this agent is known on the game's command line, to leave it out. */
	public static final String JAR = "spawnproof-stand-in.jar";
	/** Says to take the game's command from the process that started this one, which is the stand-in. */
	static final String FOR_PARENT = "--for-parent";

	private GameStandIn() {}

	public static void premain(String args) {
		String java = System.getenv(JAVA);
		String classpath = System.getenv(CLASSPATH);
		String hider = System.getenv(HIDER);
		String desktop = System.getenv(DESKTOP);
		List<String> command;
		if (java != null && classpath != null) {
			command = List.of(java, "-Xmx128m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp", classpath,
				"io.github.gabepurc.spawnproof.run.TestRun", FOR_PARENT);
		} else if (hider != null && desktop != null) {
			command = List.of(hider, desktop, FOR_PARENT, JAR);
		} else {
			return;
		}
		int code = 1;
		try {
			code = new ProcessBuilder(command).inheritIO().start().waitFor();
		} catch (Exception e) {
			System.out.println("[spawnproof] couldn't start " + command.get(0) + " in the game's place: " + e);
		}
		System.out.flush();
		// (Halted, not exited: what the game would do on its way out isn't wanted.)
		Runtime.getRuntime().halt(code);
	}
}
