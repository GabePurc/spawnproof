package io.github.gabepurc.spawnproof.selftest;

import io.github.gabepurc.spawnproof.game.ClientGameTest;
import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;

/** A plain client game test, given the game and nothing else: the runner runs it as one test. */
public final class PlainTest implements ClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		context.waitTicks(5);
	}
}
