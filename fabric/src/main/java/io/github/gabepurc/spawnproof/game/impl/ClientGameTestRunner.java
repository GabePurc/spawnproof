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

import io.github.gabepurc.spawnproof.game.impl.context.ClientGameTestContextImpl;
import io.github.gabepurc.spawnproof.game.impl.threading.ThreadingImpl;
import io.github.gabepurc.spawnproof.game.impl.util.WindowHooks;

public class ClientGameTestRunner {
	/** The test that's running, set by Spawnproof's runner: template images are looked for in its jar. */
	public static volatile Object currentlyRunningGameTest = null;

	public static void start() {
		// make the game think the window is focused
		((WindowHooks) (Object) Minecraft.getInstance().getWindow()).fabric_focus();

		// Spawnproof's runner runs every test, and does between them what this class did in Fabric's framework: default
		// options before a test; keys up, the window and cursor back, and a look at where the game was left after it.
		ThreadingImpl.runTestThread(() -> new io.github.gabepurc.spawnproof.fabric.Runner().runTest(new ClientGameTestContextImpl()));
	}
}
