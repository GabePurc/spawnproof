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

package io.github.gabepurc.spawnproof.game.mixin.input;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.gabepurc.spawnproof.game.impl.TestInputImpl;

@Mixin(InputConstants.class)
public class InputConstantsMixin {
	@Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
	//? if >=26.3 {
	private static void useGameTestInputForKeyDown(int keyCode, CallbackInfoReturnable<Boolean> cir) {
	//?} elif >=1.21.9 {
	/*private static void useGameTestInputForKeyDown(com.mojang.blaze3d.platform.Window window, int keyCode, CallbackInfoReturnable<Boolean> cir) {
	*///?} else
	/*private static void useGameTestInputForKeyDown(long window, int keyCode, CallbackInfoReturnable<Boolean> cir) {*/
		cir.setReturnValue(TestInputImpl.isKeyDown(keyCode));
	}

	//? if >=26.3 {
	@Inject(method = {"grabMouse", "releaseMouse"}, at = @At("HEAD"), cancellable = true)
	private static void disableCursorGrabbing(CallbackInfo ci) {
		ci.cancel();
	}
	//?} else {
	/*@Inject(method = {"setupKeyboardCallbacks", "setupMouseCallbacks"}, at = @At("HEAD"), cancellable = true)
	private static void dontAttachCallbacks(CallbackInfo ci) {
		ci.cancel();
	}

	@Inject(method = "grabOrReleaseMouse", at = @At("HEAD"), cancellable = true)
	private static void disableCursorGrabbing(CallbackInfo ci) {
		ci.cancel();
	}
	*///?}
}
