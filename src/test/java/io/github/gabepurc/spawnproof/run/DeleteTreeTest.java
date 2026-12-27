package io.github.gabepurc.spawnproof.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeleteTreeTest {
	@TempDir
	Path temp;

	@Test
	void deletesReadOnlyFilesToo() throws IOException {
		Path tree = temp.resolve("tree");
		Files.createDirectories(tree.resolve("a/b"));
		Path file = Files.writeString(tree.resolve("a/b/object"), "as git keeps them");
		assertTrue(file.toFile().setReadOnly());
		MergedResults.deleteTree(tree);
		assertFalse(Files.exists(tree));
		MergedResults.deleteTree(tree); // nothing there, nothing to do
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void leavesWhatAJunctionStandsFor() throws Exception {
		Path elsewhere = Files.createDirectories(temp.resolve("elsewhere"));
		Path precious = Files.writeString(elsewhere.resolve("precious.txt"), "keep me");
		Path tree = Files.createDirectories(temp.resolve("tree/inside"));
		Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", tree.resolve("junction").toString(), elsewhere.toString()).start();
		p.getInputStream().readAllBytes();
		assertEquals(0, p.waitFor());
		assertTrue(Files.exists(tree.resolve("junction/precious.txt")));

		MergedResults.deleteTree(tree.getParent());
		assertFalse(Files.exists(tree.getParent()));
		assertEquals("keep me", Files.readString(precious));
	}
}
