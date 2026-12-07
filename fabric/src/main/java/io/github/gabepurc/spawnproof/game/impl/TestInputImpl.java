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
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;

import com.google.common.base.Preconditions;
import com.mojang.blaze3d.platform.InputConstants;
//? if >=26.3
import org.lwjgl.sdl.SDLKeyboard;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
//? if >=1.21.9 {
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
//?}
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;

import io.github.gabepurc.spawnproof.game.TestInput;
import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;
import io.github.gabepurc.spawnproof.game.impl.threading.ThreadingImpl;
import io.github.gabepurc.spawnproof.game.impl.util.WindowHooks;
import io.github.gabepurc.spawnproof.game.mixin.input.KeyMappingAccessor;
import io.github.gabepurc.spawnproof.game.mixin.input.KeyboardHandlerAccessor;
import io.github.gabepurc.spawnproof.game.mixin.input.MouseHandlerAccessor;

public final class TestInputImpl implements TestInput {
	private static final Set<InputConstants.Key> KEYS_DOWN = new HashSet<>();
	private static final boolean IS_MACOS = Util.getPlatform() == Util.OS.OSX;
	private final ClientGameTestContext context;

	public TestInputImpl(ClientGameTestContext context) {
		this.context = context;
	}

	public static boolean isKeyDown(int keyCode) {
		return KEYS_DOWN.contains(InputConstants.Type.KEYBOARD.getOrCreate(keyCode));
	}

	public void clearKeysDown() {
		for (InputConstants.Key key : new ArrayList<>(KEYS_DOWN)) {
			releaseKey(key);
		}
	}

	@Override
	public void holdKey(KeyMapping keyMapping) {
		ThreadingImpl.checkOnGametestThread("holdKey");
		Preconditions.checkNotNull(keyMapping, "keyMapping");

		holdKey(getBoundKey(keyMapping, "hold"));
	}

	@Override
	public void holdKey(Function<Options, KeyMapping> keyMappingGetter) {
		ThreadingImpl.checkOnGametestThread("holdKey");
		Preconditions.checkNotNull(keyMappingGetter, "keyMappingGetter");

		KeyMapping keyMapping = context.computeOnClient(client -> keyMappingGetter.apply(client.options));
		holdKey(keyMapping);
	}

	@Override
	public void holdKey(InputConstants.Key key) {
		ThreadingImpl.checkOnGametestThread("holdKey");
		Preconditions.checkNotNull(key, "key");

		if (KEYS_DOWN.add(key)) {
			context.runOnClient(client -> pressOrReleaseKey(client, key, InputConstants.PRESS));
		}
	}

	@Override
	public void holdKey(int keyCode) {
		ThreadingImpl.checkOnGametestThread("holdKey");

		holdKey(InputConstants.Type.KEYBOARD.getOrCreate(keyCode));
	}

	@Override
	public void holdMouse(int button) {
		ThreadingImpl.checkOnGametestThread("holdMouse");

		holdKey(InputConstants.Type.MOUSE.getOrCreate(button));
	}

	@Override
	public void holdControl() {
		ThreadingImpl.checkOnGametestThread("holdControl");

		holdKey(IS_MACOS ? InputConstants.KEY_LGUI : InputConstants.KEY_LCONTROL);
	}

	@Override
	public void holdShift() {
		ThreadingImpl.checkOnGametestThread("holdShift");

		holdKey(InputConstants.KEY_LSHIFT);
	}

	@Override
	public void holdAlt() {
		ThreadingImpl.checkOnGametestThread("holdAlt");

		holdKey(InputConstants.KEY_LALT);
	}

	@Override
	public void releaseKey(KeyMapping keyMapping) {
		ThreadingImpl.checkOnGametestThread("releaseKey");
		Preconditions.checkNotNull(keyMapping, "keyMapping");

		releaseKey(getBoundKey(keyMapping, "release"));
	}

	@Override
	public void releaseKey(Function<Options, KeyMapping> keyMappingGetter) {
		ThreadingImpl.checkOnGametestThread("releaseKey");
		Preconditions.checkNotNull(keyMappingGetter, "keyMappingGetter");

		KeyMapping keyMapping = context.computeOnClient(client -> keyMappingGetter.apply(client.options));
		releaseKey(keyMapping);
	}

	@Override
	public void releaseKey(InputConstants.Key key) {
		ThreadingImpl.checkOnGametestThread("releaseKey");
		Preconditions.checkNotNull(key, "key");

		if (KEYS_DOWN.remove(key)) {
			context.runOnClient(client -> pressOrReleaseKey(client, key, InputConstants.RELEASE));
		}
	}

	@Override
	public void releaseKey(int keyCode) {
		ThreadingImpl.checkOnGametestThread("releaseKey");

		releaseKey(InputConstants.Type.KEYBOARD.getOrCreate(keyCode));
	}

	@Override
	public void releaseMouse(int button) {
		ThreadingImpl.checkOnGametestThread("releaseMouse");

		releaseKey(InputConstants.Type.MOUSE.getOrCreate(button));
	}

	@Override
	public void releaseControl() {
		ThreadingImpl.checkOnGametestThread("releaseControl");

		releaseKey(IS_MACOS ? InputConstants.KEY_LGUI : InputConstants.KEY_LCONTROL);
	}

	@Override
	public void releaseShift() {
		ThreadingImpl.checkOnGametestThread("releaseShift");

		releaseKey(InputConstants.KEY_LSHIFT);
	}

	@Override
	public void releaseAlt() {
		ThreadingImpl.checkOnGametestThread("releaseAlt");

		releaseKey(InputConstants.KEY_LALT);
	}

	private static void pressOrReleaseKey(Minecraft client, InputConstants.Key key, int action) {
		switch (key.getType()) {
			//? if >=26.3 {
			case KEYBOARD -> ((KeyboardHandlerAccessor) client.keyboardHandler).invokeKeyPress(client.getWindow().handle(), action, new KeyEvent(key.getValue(), SDLKeyboard.SDL_GetKeyFromScancode(key.getValue(), (short) 0, false), 0));
			//?} elif >=1.21.9 {
			/*case KEYSYM -> ((KeyboardHandlerAccessor) client.keyboardHandler).invokeKeyPress(client.getWindow().handle(), action, new KeyEvent(key.getValue(), 0, 0));
			case SCANCODE -> ((KeyboardHandlerAccessor) client.keyboardHandler).invokeKeyPress(client.getWindow().handle(), action, new KeyEvent(-1, key.getValue(), 0));
			*///?} else {
			/*case KEYSYM -> ((KeyboardHandlerAccessor) client.keyboardHandler).invokeKeyPress(client.getWindow().handle(), key.getValue(), 0, action, 0);
			case SCANCODE -> ((KeyboardHandlerAccessor) client.keyboardHandler).invokeKeyPress(client.getWindow().handle(), -1, key.getValue(), action, 0);
			*///?}
			//? if >=1.21.9 {
			case MOUSE -> ((MouseHandlerAccessor) client.mouseHandler).invokeOnButton(client.getWindow().handle(), new MouseButtonInfo(key.getValue(), 0), action);
			//?} else
			/*case MOUSE -> ((MouseHandlerAccessor) client.mouseHandler).invokeOnButton(client.getWindow().handle(), key.getValue(), action, 0);*/
		}
	}

	@Override
	public void pressKey(KeyMapping keyMapping) {
		ThreadingImpl.checkOnGametestThread("pressKey");
		Preconditions.checkNotNull(keyMapping, "keyMapping");

		pressKey(getBoundKey(keyMapping, "press"));
	}

	@Override
	public void pressKey(Function<Options, KeyMapping> keyMappingGetter) {
		ThreadingImpl.checkOnGametestThread("pressKey");
		Preconditions.checkNotNull(keyMappingGetter, "keyMappingGetter");

		KeyMapping keyMapping = context.computeOnClient(client -> keyMappingGetter.apply(client.options));
		pressKey(keyMapping);
	}

	@Override
	public void pressKey(InputConstants.Key key) {
		ThreadingImpl.checkOnGametestThread("pressKey");
		Preconditions.checkNotNull(key, "key");

		holdKey(key);
		releaseKey(key);
		context.waitTick();
	}

	@Override
	public void pressKey(int keyCode) {
		ThreadingImpl.checkOnGametestThread("pressKey");

		pressKey(InputConstants.Type.KEYBOARD.getOrCreate(keyCode));
	}

	@Override
	public void pressMouse(int button) {
		ThreadingImpl.checkOnGametestThread("pressMouse");

		pressKey(InputConstants.Type.MOUSE.getOrCreate(button));
	}

	@Override
	public void holdKeyFor(KeyMapping keyMapping, int ticks) {
		ThreadingImpl.checkOnGametestThread("holdKeyFor");
		Preconditions.checkNotNull(keyMapping, "keyMapping");
		Preconditions.checkArgument(ticks >= 0, "ticks cannot be negative");

		holdKeyFor(getBoundKey(keyMapping, "hold"), ticks);
	}

	@Override
	public void holdKeyFor(Function<Options, KeyMapping> keyMappingGetter, int ticks) {
		ThreadingImpl.checkOnGametestThread("holdKeyFor");
		Preconditions.checkNotNull(keyMappingGetter, "keyMappingGetter");
		Preconditions.checkArgument(ticks >= 0, "ticks cannot be negative");

		KeyMapping keyMapping = context.computeOnClient(client -> keyMappingGetter.apply(client.options));
		holdKeyFor(keyMapping, ticks);
	}

	@Override
	public void holdKeyFor(InputConstants.Key key, int ticks) {
		ThreadingImpl.checkOnGametestThread("holdKeyFor");
		Preconditions.checkNotNull(key, "key");
		Preconditions.checkArgument(ticks >= 0, "ticks cannot be negative");

		holdKey(key);
		context.waitTicks(ticks);
		releaseKey(key);
	}

	@Override
	public void holdKeyFor(int keyCode, int ticks) {
		ThreadingImpl.checkOnGametestThread("holdKeyFor");
		Preconditions.checkArgument(ticks >= 0, "ticks cannot be negative");

		holdKeyFor(InputConstants.Type.KEYBOARD.getOrCreate(keyCode), ticks);
	}

	@Override
	public void holdMouseFor(int button, int ticks) {
		ThreadingImpl.checkOnGametestThread("holdMouseFor");
		Preconditions.checkArgument(ticks >= 0, "ticks cannot be negative");

		holdKeyFor(InputConstants.Type.MOUSE.getOrCreate(button), ticks);
	}

	@Override
	public void lookAt(float yaw, float pitch) {
		ThreadingImpl.checkOnGametestThread("lookAt");
		Preconditions.checkArgument(Float.isFinite(yaw), "yaw must be finite");
		Preconditions.checkArgument(Float.isFinite(pitch), "pitch must be finite");

		context.runOnClient(client -> {
			Preconditions.checkState(client.player != null, "player must be present to look");
			client.player.setYRot(yaw);
			client.player.setXRot(pitch);
		});
	}

	@Override
	public void lookAt(BlockPos pos) {
		ThreadingImpl.checkOnGametestThread("lookAt");
		Preconditions.checkNotNull(pos, "pos");

		context.runOnClient(client -> {
			Preconditions.checkState(client.player != null, "player must be present to look");
			client.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(pos));
		});
	}

	private static void typeOne(Minecraft client, int codePoint) {
		//? if >=26.1 {
		((KeyboardHandlerAccessor) client.keyboardHandler).invokeCharTyped(client.getWindow().handle(), new CharacterEvent(codePoint));
		//?} elif >=1.21.9 {
		/*((KeyboardHandlerAccessor) client.keyboardHandler).invokeCharTyped(client.getWindow().handle(), new CharacterEvent(codePoint, 0));
		*///?} else
		/*((KeyboardHandlerAccessor) client.keyboardHandler).invokeCharTyped(client.getWindow().handle(), codePoint, 0);*/
	}

	@Override
	public void typeChar(int codePoint) {
		ThreadingImpl.checkOnGametestThread("typeChar");

		context.runOnClient(client -> typeOne(client, codePoint));
	}

	@Override
	public void typeChars(String chars) {
		ThreadingImpl.checkOnGametestThread("typeChars");

		context.runOnClient(client -> {
			chars.chars().forEach(codePoint -> typeOne(client, codePoint));
		});
	}

	@Override
	public void scroll(double amount) {
		ThreadingImpl.checkOnGametestThread("scroll");

		scroll(0, amount);
	}

	@Override
	public void scroll(double xAmount, double yAmount) {
		ThreadingImpl.checkOnGametestThread("scroll");

		context.runOnClient(client -> ((MouseHandlerAccessor) client.mouseHandler).invokeOnScroll(client.getWindow().handle(), xAmount, yAmount));
	}

	@Override
	public void setCursorPos(double x, double y) {
		ThreadingImpl.checkOnGametestThread("setCursorPos");

		//? if >=26.3 {
		context.runOnClient(client -> ((MouseHandlerAccessor) client.mouseHandler).invokeOnMove(
				client.getWindow().handle(), x, y, x - client.mouseHandler.xpos(), y - client.mouseHandler.ypos()
		));
		//?} else
		/*context.runOnClient(client -> ((MouseHandlerAccessor) client.mouseHandler).invokeOnMove(client.getWindow().handle(), x, y));*/
	}

	@Override
	public void moveCursor(double deltaX, double deltaY) {
		ThreadingImpl.checkOnGametestThread("moveCursor");

		context.runOnClient(client -> {
			double newX = client.mouseHandler.xpos() + deltaX;
			double newY = client.mouseHandler.ypos() + deltaY;
			//? if >=26.3 {
			((MouseHandlerAccessor) client.mouseHandler).invokeOnMove(client.getWindow().handle(), newX, newY, deltaX, deltaY);
			//?} else
			/*((MouseHandlerAccessor) client.mouseHandler).invokeOnMove(client.getWindow().handle(), newX, newY);*/
		});
	}

	@Override
	public void resizeWindow(int width, int height) {
		ThreadingImpl.checkOnGametestThread("resizeWindow");
		Preconditions.checkArgument(width > 0, "width must be positive");
		Preconditions.checkArgument(height > 0, "height must be positive");

		context.runOnClient(client -> ((WindowHooks) (Object) client.getWindow()).fabric_resize(width, height));
	}

	private static InputConstants.Key getBoundKey(KeyMapping keyMapping, String action) {
		InputConstants.Key boundKey = ((KeyMappingAccessor) keyMapping).spawnproof$getKey();

		if (boundKey == InputConstants.UNKNOWN) {
			throw new AssertionError("Cannot %s binding '%s' because it isn't bound to a key".formatted(action, keyMapping.getName()));
		}

		return boundKey;
	}
}
