package io.github.gabepurc.spawnproof.selftest;

import io.github.gabepurc.spawnproof.test.SpawnproofTest;
import io.github.gabepurc.spawnproof.test.TestContext;

import java.util.Set;
import java.util.concurrent.CountDownLatch;

/**
 * Freezes the game on purpose: its client thread waits for something that never comes, as a deadlock would, so no more
 * frames are drawn and the test never ends. For trying what notices a hung game.
 */
public final class HangingTest implements SpawnproofTest {
	@Override
	public Set<String> tags() {
		return Set.of("selftest-hanging");
	}

	@Override
	public boolean runByDefault() {
		return false;
	}

	@Override
	public void run(TestContext t) throws Exception {
		t.game().runOnClient(mc -> new CountDownLatch(1).await());
	}
}
