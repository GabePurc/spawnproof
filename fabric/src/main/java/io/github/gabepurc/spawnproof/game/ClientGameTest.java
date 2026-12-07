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

package io.github.gabepurc.spawnproof.game;

import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;

/**
 * A test that's given the game and nothing else. Spawnproof's own tests ({@code SpawnproofTest}) get the game with a way
 * to record what they find; one written like this runs inside a test of its own, and fails by throwing.
 */
public interface ClientGameTest {
	/**
	 * Runs the gametest.
	 */
	void runTest(ClientGameTestContext context);
}
