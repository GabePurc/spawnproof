package io.github.gabepurc.spawnproof.selftest;

import io.github.gabepurc.spawnproof.test.FastForward;
import io.github.gabepurc.spawnproof.test.GameClock;
import io.github.gabepurc.spawnproof.test.SpawnproofTest;
import io.github.gabepurc.spawnproof.test.TestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.util.Set;

/**
 * Fast-forwarding: the same wait drawn every frame and drawn a frame a tick. The ticks, the game's clock and the world's
 * own time come out the same; the frames and the time it takes don't. How much sooner it's over depends on the machine,
 * so that's noted, not checked.
 */
public final class FastForwardTest implements SpawnproofTest {
	private static final int TICKS = 200;

	@Override
	public Set<String> tags() {
		return Set.of("selftest");
	}

	/** What a wait came to: ticks, frames, the game's clock, the world's time, and how long it really took. */
	private record Wait(long ticks, long frames, double clockSeconds, long worldTicks, double realSeconds) {
		double framesATick() {
			return (double) frames / ticks;
		}

		double ticksASecond() {
			return ticks / realSeconds;
		}
	}

	private static Wait time(TestSingleplayerContext world, Runnable wait) {
		long ticks = GameClock.ticks();
		long frames = GameClock.frames();
		long clock = GameClock.nanos();
		long worldTime = world.getServer().computeOnServer(server -> server.overworld().getGameTime());
		long real = System.nanoTime();
		wait.run();
		return new Wait(GameClock.ticks() - ticks, GameClock.frames() - frames, (GameClock.nanos() - clock) / 1e9,
			world.getServer().computeOnServer(server -> server.overworld().getGameTime()) - worldTime, (System.nanoTime() - real) / 1e9);
	}

	@Override
	public void run(TestContext t) throws Exception {
		ClientGameTestContext game = t.game();
		if (!GameClock.onFrames()) {
			t.note("on real time there's nothing to fast-forward: the game isn't run by its frames");
			return;
		}
		// (On spawnproof.clock=ticks the whole run is drawn a frame a tick, the watched wait too.)
		boolean wholeRun = GameClock.fastForwarding();
		try (TestSingleplayerContext world = game.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();

			t.section("Watched: every frame");
			Wait watched = time(world, () -> game.waitTicks(TICKS));
			t.checkEqual("ticks counted", (long) TICKS, watched.ticks());
			if (!wholeRun) t.check("frames a tick", watched.framesATick(), 5.6, 6.2);
			t.check("seconds of the game's clock", watched.clockSeconds(), TICKS / 20.0 - 0.3, TICKS / 20.0 + 0.3);
			t.check("ticks of the world's own time", watched.worldTicks(), TICKS - 3, TICKS + 3);

			t.section("Fast-forwarded: a frame a tick");
			Wait quick = time(world, () -> t.fastForward(TICKS));
			t.checkEqual("ticks counted", (long) TICKS, quick.ticks());
			t.check("frames a tick", quick.framesATick(), 0.95, 1.1);
			t.check("seconds of the game's clock", quick.clockSeconds(), TICKS / 20.0 - 0.3, TICKS / 20.0 + 0.3);
			t.check("ticks of the world's own time", quick.worldTicks(), TICKS - 3, TICKS + 3);
			t.checkEqual("fast-forwarding once the wait is over", wholeRun, GameClock.fastForwarding());

			t.section("Anything that waits");
			long before = GameClock.ticks();
			long framesBefore = GameClock.frames();
			try (FastForward open = t.fastForward()) {
				t.check("fast-forwarding while it's open", GameClock.fastForwarding());
				game.waitFor(mc -> GameClock.ticks() - before >= 40);
			}
			t.check("frames a tick while it was open", (double) (GameClock.frames() - framesBefore) / (GameClock.ticks() - before), 0.9, 1.2);

			t.note("watched: %.0f ticks a second (%.1f frames a tick); fast-forwarded: %.0f ticks a second, %.1f times as fast",
				watched.ticksASecond(), watched.framesATick(), quick.ticksASecond(), quick.ticksASecond() / watched.ticksASecond());
		}
	}
}
