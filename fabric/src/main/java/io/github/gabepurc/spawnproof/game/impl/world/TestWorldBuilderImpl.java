/*
 * Copyright (c) 2016, 2017, 2018, 2019 FabricMC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Originally from Fabric API's fabric-client-gametest-api-v1. Changed for Horsing Around (2026): made loader-neutral,
 * so every loader and Minecraft version runs the same client tests. Changed for Spawnproof (2026): moved to this
 * package, as the game API its tests are written against.
 */

package io.github.gabepurc.spawnproof.game.impl.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.function.Consumer;

import com.google.common.base.Preconditions;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
//? if >=1.21.11 {
import net.minecraft.world.level.gamerules.GameRules;
//?} else
/*import net.minecraft.world.level.GameRules;*/
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;
import io.github.gabepurc.spawnproof.game.context.TestDedicatedServerContext;
import io.github.gabepurc.spawnproof.game.context.TestSingleplayerContext;
import io.github.gabepurc.spawnproof.game.world.TestWorldBuilder;
import io.github.gabepurc.spawnproof.game.impl.context.TestDedicatedServerContextImpl;
import io.github.gabepurc.spawnproof.game.impl.context.TestSingleplayerContextImpl;
import io.github.gabepurc.spawnproof.game.impl.threading.ThreadingImpl;
import io.github.gabepurc.spawnproof.game.impl.util.ClientGameTestImpl;
import io.github.gabepurc.spawnproof.game.impl.util.DedicatedServerImplUtil;

public class TestWorldBuilderImpl implements TestWorldBuilder {
	private static final Logger LOGGER = LoggerFactory.getLogger("spawnproof");
	private final ClientGameTestContext context;
	private boolean useConsistentSettings = true;

	private Consumer<WorldCreationUiState> settingsAdjustor = creator -> {
	};

	public TestWorldBuilderImpl(ClientGameTestContext context) {
		this.context = context;
	}

	@Override
	public TestWorldBuilder setUseConsistentSettings(boolean useConsistentSettings) {
		this.useConsistentSettings = useConsistentSettings;
		return this;
	}

	@Override
	public TestWorldBuilder adjustSettings(Consumer<WorldCreationUiState> settingsAdjuster) {
		Preconditions.checkNotNull(settingsAdjuster, "settingsAdjuster");

		this.settingsAdjustor = settingsAdjuster;
		return this;
	}

	@Override
	public TestSingleplayerContext create() {
		ThreadingImpl.checkOnGametestThread("create");
		Preconditions.checkState(!ThreadingImpl.isServerRunning, "Cannot create a world when a server is running");

		Path saveDirectory = navigateCreateWorldScreen();
		ClientGameTestImpl.waitForWorldLoad(context);

		MinecraftServer server = context.computeOnClient(Minecraft::getSingleplayerServer);
		return new TestSingleplayerContextImpl(context, new TestWorldSaveImpl(context, saveDirectory), server);
	}

	@Override
	public TestDedicatedServerContext createServer(Properties serverProperties) {
		ThreadingImpl.checkOnGametestThread("createServer");
		Preconditions.checkState(!ThreadingImpl.isServerRunning, "Cannot create a server when a server is running");

		DedicatedServerImplUtil.saveLevelDataTo = Path.of(serverProperties.getProperty("level-name", "world"));

		try {
			FileUtils.deleteDirectory(DedicatedServerImplUtil.saveLevelDataTo.toFile());
		} catch (IOException e) {
			LOGGER.error("Failed to clean up old dedicated server world", e);
		}

		try {
			navigateCreateWorldScreen();
		} finally {
			DedicatedServerImplUtil.saveLevelDataTo = null;
		}

		DedicatedServer server = DedicatedServerImplUtil.start(context, serverProperties);
		return new TestDedicatedServerContextImpl(context, server);
	}

	private Path navigateCreateWorldScreen() {
		Path saveDirectory = context.computeOnClient(client -> {
			Screen oldScreen = client.gui.screen();
			//? if >=1.21.9 {
			CreateWorldScreen.openFresh(client, () -> client.gui.setScreen(oldScreen));
			//?} else
			/*CreateWorldScreen.openFresh(client, oldScreen);*/

			if (!(client.gui.screen() instanceof CreateWorldScreen createWorldScreen)) {
				throw new AssertionError("CreateWorldScreen.show did not set the current screen");
			}

			WorldCreationUiState creator = createWorldScreen.getUiState();

			if (useConsistentSettings) {
				setConsistentSettings(creator);
			}

			settingsAdjustor.accept(creator);

			return client.getLevelSource().getBaseDir().resolve(creator.getTargetFolder());
		});

		context.clickScreenButton("selectWorld.create");

		return saveDirectory;
	}

	private static void setConsistentSettings(WorldCreationUiState creator) {
		// When adding to the list of default world creation options, remember to update the list in module documentation
		Holder<WorldPreset> flatPreset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
		creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flatPreset));
		creator.setSeed("1");
		creator.setGenerateStructures(false);
		//? if >=1.21.11 {
		creator.getGameRules().set(GameRules.ADVANCE_TIME, false, null);
		creator.getGameRules().set(GameRules.ADVANCE_WEATHER, false, null);
		creator.getGameRules().set(GameRules.SPAWN_MOBS, false, null);
		creator.getGameRules().set(GameRules.RESPAWN_RADIUS, 0, null);
		//?} else {
		/*creator.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, null);
		creator.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
		creator.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
		creator.getGameRules().getRule(GameRules.RULE_SPAWN_RADIUS).set(0, null);
		*///?}
		// When adding to the list of default world creation options, remember to update the list in module documentation
	}
}
