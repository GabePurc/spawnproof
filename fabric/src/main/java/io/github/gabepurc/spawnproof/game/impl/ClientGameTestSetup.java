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

package io.github.gabepurc.spawnproof.game.impl;

import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;

//? if fabric {
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
//? if >=1.20.5
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
//?}
import io.github.gabepurc.spawnproof.game.impl.threading.ThreadingImpl;
import io.github.gabepurc.spawnproof.game.impl.util.GameTestSyncPayload;

/**
 * Sets the game API up as the client starts, and is where it uses the loader's networking: for the one message that
 * tells a test the packets before it have arrived. Fabric runs this as a client entrypoint.
 */
//? if fabric {
public class ClientGameTestSetup implements ClientModInitializer {
//?} else
/*public class ClientGameTestSetup {*/
	public static final String MOD_ID = "spawnproof";

	//? if fabric {
	@Override
	public void onInitializeClient() {
		if (!TestSystemProperties.ENABLED) {
			return;
		}

		init();
		//? if >=1.20.5 {
		PayloadTypeRegistry.serverboundPlay().register(GameTestSyncPayload.TYPE, GameTestSyncPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(GameTestSyncPayload.TYPE, GameTestSyncPayload.CODEC);
		ClientPlayNetworking.registerGlobalReceiver(GameTestSyncPayload.TYPE, (payload, context) -> ThreadingImpl.networkSyncReceived = true);
		ServerPlayNetworking.registerGlobalReceiver(GameTestSyncPayload.TYPE, (payload, context) -> ThreadingImpl.networkSyncReceived = true);
		//?} else {
		/*ClientPlayNetworking.registerGlobalReceiver(GameTestSyncPayload.TYPE, (packet, player, sender) -> ThreadingImpl.networkSyncReceived = true);
		ServerPlayNetworking.registerGlobalReceiver(GameTestSyncPayload.TYPE, (packet, player, sender) -> ThreadingImpl.networkSyncReceived = true);
		*///?}
	}
	//?}

	public static void init() {
		ThreadingImpl.unsafeClientInstance = Minecraft.getInstance();
	}

	/** Sends the sync message to a player, from the server thread. */
	public static void sendSync(ServerPlayer player) {
		//? if fabric
		ServerPlayNetworking.send(player, GameTestSyncPayload.INSTANCE);
	}

	/** Sends the sync message to the server, from the client thread. */
	public static void sendSyncToServer() {
		//? if fabric
		ClientPlayNetworking.send(GameTestSyncPayload.INSTANCE);
	}
}
