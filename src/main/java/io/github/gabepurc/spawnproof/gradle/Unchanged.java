package io.github.gabepurc.spawnproof.gradle;

import io.github.gabepurc.spawnproof.Dirs;
import io.github.gabepurc.spawnproof.client.Text;
import io.github.gabepurc.spawnproof.daemon.DaemonConfig;
import org.gradle.api.Action;
import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.JavaExec;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * Whether a test game has to run: not if what it's made of is exactly what it was when it last passed here, and its run
 * folder stands as that pass left it or found it. A full go at a mod's tests otherwise runs every game of every build,
 * whatever changed.
 *
 * <p>Gradle asks just before the task would run, once everything it depends on is built, so the classes it would run are
 * the ones looked at. Only a pass is reused: a game that failed, hung or was stopped has none, and runs. So does a game
 * someone asked to see, and any game when the build says {@code -Pspawnproof.rerun}.
 *
 * <p>When the game does run, what it was made of is remembered, to be written down if it passes ({@link LeaseService}).
 */
final class Unchanged implements Spec<Task> {
	private final Provider<LeaseService> service;
	private final Provider<String> role;
	/** -Pspawnproof.rerun, or -Pspawnproof.visible: the game was asked for. */
	private final Provider<Boolean> askedFor;
	/** -Pspawnproof.onlyFailures: the run is of the tests that failed last time, not of all of them. */
	private final Provider<Boolean> onlyFailures;
	private final String rootDir;
	private final String projectDir;

	Unchanged(Provider<LeaseService> service, Provider<String> role, Provider<Boolean> askedFor, Provider<Boolean> onlyFailures,
		String rootDir, String projectDir) {
		this.service = service;
		this.role = role;
		this.askedFor = askedFor;
		this.onlyFailures = onlyFailures;
		this.rootDir = rootDir;
		this.projectDir = projectDir;
	}

	/** A test game task's last action, which it only gets to if the game passed: see {@link LeaseService#ran}. */
	static final class Ran implements Action<Task> {
		private final Provider<LeaseService> service;

		Ran(Provider<LeaseService> service) {
			this.service = service;
		}

		@Override
		public void execute(Task task) {
			service.get().ran(task.getPath());
		}
	}

	/** True if the task runs. */
	@Override
	public boolean isSatisfiedBy(Task task) {
		// A game someone is playing is never a test to skip; and off Spawnproof's queue (on CI, say) nothing changes.
		if (!Rules.TEST.equals(role.get()) || !(task instanceof JavaExec game)) return true;
		LeaseService builds = service.get();
		String path = task.getPath();
		if (onlyFailures.get()) {
			// A run of only what failed last time was asked for, so it runs; and if it passes, that's a pass of those tests
			// alone, which mustn't stand for the rest. If it fails, the task has no pass any more.
			builds.running(path, null, null, rootDir, projectDir, null, null);
			return true;
		}
		Supplier<String> madeOf;
		String inputs;
		try {
			// What the game is made of, now and whenever it's asked again: once more when the game has run, if it passes.
			Fingerprint of = new Fingerprint(game, Path.of(rootDir));
			madeOf = () -> {
				try {
					return of.now(builds.hashes());
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			};
			inputs = madeOf.get();
		} catch (RuntimeException e) {
			task.getLogger().info("Spawnproof: couldn't tell what {} is made of ({}), so it runs", path, e.toString());
			return true;
		}
		// Where the game runs is only known from its having run. How that folder stands now is where this game would start.
		Passes.Pass last = Passes.read(rootDir, path);
		String folder = last == null ? null : last.runFolder();
		String now = folder == null ? null : Fingerprint.runFolder(Path.of(folder), Path.of(projectDir), Path.of(rootDir), builds.hashes());
		builds.running(path, inputs, madeOf, rootDir, projectDir, folder, now);
		if (askedFor.get() || !DaemonConfig.load(Dirs.configFile()).skipUnchanged()) return true;
		if (last == null || !last.passedWith(inputs)) return true;
		if (!last.startsFrom(now)) {
			task.getLogger().info("Spawnproof: {} is what last passed, but its run folder {} is neither as that pass left it nor as it found it, "
				+ "so it runs", path, folder);
			return true;
		}
		task.getLogger().lifecycle("Spawnproof: {} isn't run again: nothing it's made of has changed since it passed {} ago. "
			+ "(-Pspawnproof.rerun runs it anyway.)", path, Text.duration(Math.max(0, System.currentTimeMillis() - last.passedAt())));
		builds.notRun(path, last.tookMs());
		return false;
	}
}
