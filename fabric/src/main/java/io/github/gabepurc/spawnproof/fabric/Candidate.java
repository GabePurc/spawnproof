package io.github.gabepurc.spawnproof.fabric;

import io.github.gabepurc.spawnproof.game.ClientGameTest;
import io.github.gabepurc.spawnproof.game.context.ClientGameTestContext;
import io.github.gabepurc.spawnproof.test.Names;
import io.github.gabepurc.spawnproof.test.SpawnproofTest;
import io.github.gabepurc.spawnproof.test.TestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A test the runner found, listed under the {@code "spawnproof"} entrypoint of a mod's fabric.mod.json: one written for
 * Spawnproof ({@link SpawnproofTest}), or a plain one that's given only the game ({@link ClientGameTest}), which runs as it
 * is with a test of its own around it.
 */
record Candidate(String name, Set<String> tags, boolean runByDefault, String mod, String className, Kind kind, Object instance) {
	static final String LISTED_UNDER = "spawnproof";

	enum Kind {
		SPAWNPROOF, PLAIN;

		String label() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	void run(ClientGameTestContext game, TestContext t) throws Exception {
		if (instance instanceof SpawnproofTest test) test.run(t);
		else if (instance instanceof ClientGameTest test) test.runTest(game);
		else if (instance instanceof Throwable e) throw new IllegalStateException("couldn't make the test " + className + " (see the cause)", e);
		else throw new IllegalStateException(className + " is listed as a test in fabric.mod.json, but it's neither a SpawnproofTest nor a ClientGameTest");
	}

	/** A class that's listed but isn't a test that can run: {@code what} is what it is instead, or why it couldn't be made. */
	private static Candidate broken(EntrypointContainer<?> c, String mod, Object what) {
		String className = c.getDefinition();
		String simple = className.substring(className.lastIndexOf('.') + 1);
		String name = simple.isEmpty() ? className : Names.of(simple);
		return new Candidate(name, Set.of(), true, mod, className, Kind.SPAWNPROOF, what);
	}

	/** Every test, in the order Fabric lists them (a mod's in the order its fabric.mod.json gives). */
	static List<Candidate> findAll() {
		List<Candidate> out = new ArrayList<>();
		for (EntrypointContainer<Object> c : FabricLoader.getInstance().getEntrypointContainers(LISTED_UNDER, Object.class)) {
			String mod = c.getProvider().getMetadata().getId();
			Object made;
			try {
				made = c.getEntrypoint();
			} catch (RuntimeException e) {
				// (Misspelt in fabric.mod.json, or its constructor threw: it runs as an error.)
				out.add(broken(c, mod, e));
				continue;
			}
			if (made instanceof SpawnproofTest test) {
				Set<String> tags = new LinkedHashSet<>();
				for (String tag : test.tags()) tags.add(tag.toLowerCase(Locale.ROOT));
				out.add(new Candidate(test.name().toLowerCase(Locale.ROOT), tags, test.runByDefault(), mod, test.getClass().getName(), Kind.SPAWNPROOF, test));
			} else if (made instanceof ClientGameTest) {
				out.add(new Candidate(Names.of(made.getClass()), Set.of(), true, mod, made.getClass().getName(), Kind.PLAIN, made));
			} else {
				out.add(broken(c, mod, made));
			}
		}
		return out;
	}

	/**
	 * The classes mods list for Fabric's own client game tests ({@code "fabric-client-gametest"}). Spawnproof ran those once,
	 * and doesn't now, so a run says which ones it left out.
	 */
	static List<String> listedForFabric() {
		List<String> out = new ArrayList<>();
		for (EntrypointContainer<Object> c : FabricLoader.getInstance().getEntrypointContainers("fabric-client-gametest", Object.class)) {
			out.add(c.getDefinition());
		}
		return out;
	}
}
