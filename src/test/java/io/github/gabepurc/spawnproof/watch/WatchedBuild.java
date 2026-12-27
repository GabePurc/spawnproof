package io.github.gabepurc.spawnproof.watch;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * The build of the mod in WatchFunctionalTest, run by its stand-in Gradle wrapper. Its one test fails when the commit has
 * fail.txt; with broken.txt the build fails before it, and with slow.txt it takes a minute. While Spawnproof's home has a
 * file named hold, it waits.
 */
final class WatchedBuild {
	private WatchedBuild() {}

	public static void main(String[] args) throws Exception {
		System.out.println("fake gradle " + String.join(" ", args));
		if (Files.exists(Path.of("slow.txt"))) Thread.sleep(60_000);
		while (Files.exists(Path.of(System.getenv("SPAWNPROOF_HOME"), "hold"))) Thread.sleep(100);
		if (Files.exists(Path.of("broken.txt"))) {
			System.out.println("* What went wrong:\nCompilation failed: the code doesn't build\n* Try:");
			System.exit(1);
		}
		boolean ok = !Files.exists(Path.of("fail.txt"));
		String status = ok ? "passed" : "failed";
		int failed = ok ? 0 : 1;
		Path out = Path.of("build/run/spawnproof").toAbsolutePath();
		Files.createDirectories(out);
		Files.writeString(out.resolve("results.json"), """
			{"format":"spawnproof-results","status":"%s","counts":{"tests":1,"passed":%d,"failed":%d,"errors":0,"notRun":0,"checks":1,"failedChecks":%d},
			 "tests":[{"name":"rides","status":"%s","failedChecks":%d,"checks":[{"name":"stays on","ok":%s}]}]}
			""".formatted(status, 1 - failed, failed, failed, status, failed, ok));
		Files.writeString(out.resolve("args.txt"), String.join(" ", args));
		Files.writeString(Path.of(System.getenv("SPAWNPROOF_RESULTS_LOG")),
			"{\"task\":\":runClientGameTest\",\"results\":\"" + out.resolve("results.json").toString().replace("\\", "\\\\") + "\"}\n",
			StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		System.exit(failed);
	}
}
