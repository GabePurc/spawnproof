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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** The game API's mixins apply only in a client test game ({@code -Dspawnproof.gametest}). */
public class ClientGameTestMixinConfigPlugin implements IMixinConfigPlugin {
	static final boolean ENABLED = System.getProperty("spawnproof.gametest") != null;

	@Override
	public void onLoad(String mixinPackage) {
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return ENABLED;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	/** The hooks only some versions have (the config lists the rest). */
	@Override
	public List<String> getMixins() {
		List<String> mixins = new ArrayList<>();
		//? if >=26.3 {
		mixins.add("input.SDLEventHandlerMixin");
		//?} else
		/*mixins.add("input.MonitorManagerMixin");*/
		//? if >=26.2
		mixins.add("input.VulkanGpuSurfaceMixin");
		//? if >=1.21.6
		mixins.add("input.GlCommandEncoderMixin");
		//? if >=26.1
		mixins.add("world.GameRulesAccessor");
		//? if >=1.21
		mixins.add("screenshot.DeltaTrackerDefaultValueAccessor");
		return mixins;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
