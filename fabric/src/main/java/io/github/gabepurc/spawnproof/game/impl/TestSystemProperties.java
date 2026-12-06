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

import org.jspecify.annotations.Nullable;

public final class TestSystemProperties {
	private TestSystemProperties() {
	}

	// Whether client gametests are to be run. Reference the field in the mixin config plugin rather than the other way
	// round so that this class isn't loaded before mixins are bootstrapped.
	public static final boolean ENABLED = ClientGameTestMixinConfigPlugin.ENABLED;

	// The resources path of the test mod to be written to by (e.g. screenshot) regression tests.
	@Nullable
	public static final String TEST_MOD_RESOURCES_PATH = System.getProperty("spawnproof.gametest.testModResourcesPath");

	// Disable the joining of async stack traces in ThreadingImpl.
	public static final boolean DISABLE_JOIN_ASYNC_STACK_TRACES = System.getProperty("spawnproof.gametest.disableJoinAsyncStackTraces") != null;

}
