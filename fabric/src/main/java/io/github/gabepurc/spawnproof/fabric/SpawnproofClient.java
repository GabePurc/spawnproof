package io.github.gabepurc.spawnproof.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Stops a game that was set up for Fabric's own client game tests, as builds using Spawnproof were until it had a game API
 * of its own. Fabric's framework would start, find none of Spawnproof's tests, and end as if all was well: a build that
 * passes having tested nothing. The two can't share a game either: each takes over the game's main loop.
 */
public final class SpawnproofClient implements ClientModInitializer {
	private static final String SET_UP = "Fabric's own off (enableClientGameTests = false in fabricApi.configureTests) and a run of the "
		+ "game with -Dspawnproof.gametest: https://github.com/GabePurc/spawnproof/blob/main/fabric/README.md#setup";

	@Override
	public void onInitializeClient() {
		if (System.getProperty("fabric.client.gametest") == null) return;
		if (Settings.TEST_RUN) {
			throw new IllegalStateException("Spawnproof: this game was started for Fabric's client game tests and Spawnproof's at once "
				+ "(-Dfabric.client.gametest and -Dspawnproof.gametest), and only one of them can run a game. Spawnproof's tests need " + SET_UP);
		}
		if (!FabricLoader.getInstance().getEntrypointContainers(Candidate.LISTED_UNDER, Object.class).isEmpty()) {
			throw new IllegalStateException("Spawnproof: this game was started for Fabric's own client game tests (-Dfabric.client.gametest), "
				+ "which Spawnproof no longer runs inside, so its tests wouldn't run. They need " + SET_UP);
		}
	}
}
