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

package io.github.gabepurc.spawnproof.game.context;

import org.jetbrains.annotations.ApiStatus;

/**
 * Context for a client gametest containing various helpful functions while an in-process dedicated server is running.
 * This class implements {@link AutoCloseable} and is intended to be used in a try-with-resources statement. When
 * closed, the dedicated server will be stopped.
 *
 * <p>Dedicated servers will only run if the EULA has been accepted in {@code eula.txt}. If you have read and accepted
 * the <a href="https://aka.ms/MinecraftEULA">Minecraft EULA</a>, have your build write {@code eula=true} to that file in
 * the test game's folder before it starts.
 *
 * <p>Unless otherwise specified, methods in this class can only be called on the client gametest thread.
 */
@ApiStatus.NonExtendable
public interface TestDedicatedServerContext extends TestServerContext, AutoCloseable {
	/**
	 * Connects the client to the dedicated server. The resulting connection is intended to be used in a
	 * try-with-resources statement.
	 *
	 * @return The connection handle to the dedicated server
	 */
	TestDedicatedServerConnection connect();

	/**
	 * Stops the dedicated server.
	 */
	@Override
	void close();
}
