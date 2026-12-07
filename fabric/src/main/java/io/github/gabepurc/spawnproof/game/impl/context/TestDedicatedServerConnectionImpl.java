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

package io.github.gabepurc.spawnproof.game.impl.context;

import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;
import io.github.gabepurc.spawnproof.game.context.TestDedicatedServerConnection;
import io.github.gabepurc.spawnproof.game.impl.threading.ThreadingImpl;

public class TestDedicatedServerConnectionImpl extends TestServerConnectionImpl implements TestDedicatedServerConnection {
	public TestDedicatedServerConnectionImpl(ClientGameTestContext context, TestServerContextImpl serverContext) {
		super(context, serverContext);
	}

	@Override
	public void close() {
		ThreadingImpl.checkOnGametestThread("close");

		context.runOnClient(client -> {
			if (client.level == null) {
				throw new AssertionError("Disconnected from server before closing the test server connection");
			}

			//? if >=1.21.6 {
			client.level.disconnect(Component.literal("Disconnecting"));
			client.disconnectWithSavingScreen();
			//?} else
			/*io.github.gabepurc.spawnproof.game.impl.util.ClientGameTestImpl.leaveWorld(client, Component.literal("Disconnecting"), new net.minecraft.client.gui.screens.GenericMessageScreen(Component.translatable("menu.savingLevel")));*/
		});

		context.waitFor(client -> client.level == null);
		context.waitTicks(2);
		context.setScreen(TitleScreen::new);
	}
}
