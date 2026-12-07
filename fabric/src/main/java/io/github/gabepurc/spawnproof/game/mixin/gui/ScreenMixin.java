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

package io.github.gabepurc.spawnproof.game.mixin.gui;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

@Mixin(Screen.class)
public class ScreenMixin {
	//? if >=26.2 {
	@Inject(method = "extractPanorama", at = @At("HEAD"))
	private void disableRotatingPanoramaForClientGameTests(CallbackInfo ci) {
		Minecraft.getInstance().gameRenderer.panorama().holdSpin();
	}
	//?} elif >=1.21.9 {
	/*@com.llamalad7.mixinextras.injector.ModifyReturnValue(method = "panoramaShouldSpin", at = @At("RETURN"))
	private boolean disableRotatingPanoramaForClientGameTests(boolean original) {
		return false;
	}
	*///?}
}
