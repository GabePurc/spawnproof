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

package io.github.gabepurc.spawnproof.game.impl.util;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.mojang.authlib.GameProfile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;
import net.minecraft.server.Main;
import net.minecraft.server.dedicated.DedicatedServer;
//? if >=1.21.9
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.UserWhiteListEntry;
import net.minecraft.util.Util;

import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;
import io.github.gabepurc.spawnproof.game.impl.threading.ThreadingImpl;

public final class DedicatedServerImplUtil {
	private static final Logger LOGGER = LoggerFactory.getLogger("spawnproof");
	private static final Properties DEFAULT_SERVER_PROPERTIES = Util.make(new Properties(), properties -> {
		// When adding to the list of default server options, remember to update the list in module documentation

		// allow non-authenticated connections from localhost
		properties.setProperty("online-mode", "false");

		// disable sync-chunk-writes on unix systems, it slows world saving down a LOT and doesn't really help anything
		properties.setProperty("sync-chunk-writes", String.valueOf(Util.getPlatform() == Util.OS.WINDOWS));

		// allow non-opped players to place blocks at spawn
		properties.setProperty("spawn-protection", "0");

		// stops other players from joining the server and interfering with the tests
		properties.setProperty("max-players", "1");

		// When adding to the list of default server options, remember to update the list in module documentation
	});

	// If this field is set, it causes the create world screen to write the level.dat file to the specified folder
	@Nullable
	public static Path saveLevelDataTo = null;
	@Nullable
	public static CompletableFuture<DedicatedServer> serverFuture = null;

	private DedicatedServerImplUtil() {
	}

	public static DedicatedServer start(ClientGameTestContext context, Properties serverProperties) {
		setupServer(serverProperties);
		serverFuture = new CompletableFuture<>();

		// (NeoForge 1.21.1's server main declares that it throws.)
		new Thread(() -> {
			try {
				Main.main(new String[]{});
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}).start();

		DedicatedServer server;

		try {
			server = serverFuture.get(10, TimeUnit.SECONDS);
		} catch (InterruptedException | ExecutionException | TimeoutException e) {
			throw new RuntimeException(e);
		} finally {
			serverFuture = null;
		}

		context.waitFor(client -> ThreadingImpl.isServerRunning && ThreadingImpl.serverCanAcceptTasks);
		whitelistClient(context, server);
		return server;
	}

	private static void whitelistClient(ClientGameTestContext context, DedicatedServer server) {
		//? if >=1.20.2 {
		GameProfile clientProfile = context.computeOnClient(Minecraft::getGameProfile);
		//?} else
		/*GameProfile clientProfile = context.computeOnClient(client -> client.getUser().getGameProfile());*/
		//? if >=1.21.9 {
		ThreadingImpl.runOnServer(() -> server.getPlayerList().getWhiteList().add(new UserWhiteListEntry(new NameAndId(clientProfile))));
		//?} else
		/*ThreadingImpl.runOnServer(() -> server.getPlayerList().getWhiteList().add(new UserWhiteListEntry(clientProfile)));*/
	}

	private static void setupServer(Properties customServerProperties) {
		Properties serverProperties = new Properties();
		serverProperties.putAll(DEFAULT_SERVER_PROPERTIES);
		serverProperties.putAll(customServerProperties);

		try {
			try (BufferedWriter writer = Files.newBufferedWriter(Path.of("server.properties"))) {
				serverProperties.store(writer, null);
			}
		} catch (IOException e) {
			LOGGER.error("Failed to write server properties", e);
		}
	}
}
