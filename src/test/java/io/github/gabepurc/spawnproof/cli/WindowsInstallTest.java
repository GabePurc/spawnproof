package io.github.gabepurc.spawnproof.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The spawnproof command on Windows, and the PATH it goes on. */
@EnabledOnOs(OS.WINDOWS)
class WindowsInstallTest {
	private static String said(int code, List<String> command) throws Exception {
		Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
		p.getOutputStream().close();
		String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		assertEquals(code, p.waitFor(), said);
		return said;
	}

	@Test
	void theCommandIsFoundByItsNameInEveryTerminal(@TempDir Path temp) throws Exception {
		Path bin = temp.resolve("a user's 100% own/bin");
		// (Spawnproof's classes, here, where install has its jar.)
		WindowsInstall.writeCommand(bin, Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
		List<List<String>> terminals = new ArrayList<>(List.of(List.of("cmd.exe", "/d", "/c", "spawnproof pr nonsense"),
			List.of("powershell.exe", "-NoProfile", "-Command", "spawnproof pr nonsense; exit $LASTEXITCODE")));
		Path bash = Path.of(System.getenv("ProgramFiles"), "Git", "bin", "bash.exe");
		if (Files.isRegularFile(bash)) terminals.add(List.of(bash.toString(), "-c", "spawnproof pr nonsense"));
		for (List<String> terminal : terminals) {
			ProcessBuilder pb = new ProcessBuilder(terminal).redirectErrorStream(true);
			// (Often it's called Path, and Java would take PATH for another variable. Given both, Git Bash reads the wrong one.)
			String name = pb.environment().keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
			pb.environment().merge(name, bin.toString(), (path, added) -> added + ";" + path);
			Process p = pb.start();
			p.getOutputStream().close();
			String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			// What it says to arguments it can't use, which shows they got through, and its own exit code.
			assertTrue(said.contains("pr <number>"), terminal + " said: " + said);
			assertEquals(2, p.waitFor(), terminal + " said: " + said);
		}
	}

	@Test
	void theUsersFolderIsLeftToItsVariable() {
		assertEquals("%USERPROFILE%\\jdk 25\\100%%\\java.exe", WindowsInstall.inCmd(System.getenv("USERPROFILE") + "\\jdk 25\\100%\\java.exe"));
		assertEquals("%LOCALAPPDATA%\\spawnproof", WindowsInstall.inCmd(System.getenv("LOCALAPPDATA") + "\\spawnproof"));
		assertEquals("C:\\Program Files\\java.exe", WindowsInstall.inCmd("C:\\Program Files\\java.exe"));
	}

	@Test
	void aFolderIsFoundOnThePathHoweverItsWritten() {
		Path dir = Path.of("C:\\Users\\me\\.local\\bin");
		assertTrue(WindowsInstall.onPath(dir, "C:\\Windows;c:\\users\\ME\\.local\\bin\\"));
		assertFalse(WindowsInstall.onPath(dir, "C:\\Windows;C:\\Users\\me\\.local\\bin2"));
		assertFalse(WindowsInstall.onPath(dir, null));
	}

	@Test
	void thePathIsAddedToOnceAndKeptAsItsWritten() throws Exception {
		// A key of the test's own: never the PATH of whoever runs it.
		String key = "Software\\spawnproof-test-" + UUID.randomUUID();
		Path dir = Path.of("C:\\Users\\me\\.local\\bin");
		try {
			WindowsInstall.addToPath(dir, key);
			assertEquals("REG_EXPAND_SZ C:\\Users\\me\\.local\\bin", path(key));
			said(0, List.of("reg.exe", "add", "HKCU\\" + key, "/v", "Path", "/t", "REG_EXPAND_SZ", "/d", "%SystemRoot%\\my tools;C:\\b;", "/f"));
			for (int i = 0; i < 2; i++) {
				WindowsInstall.addToPath(dir, key);
				assertEquals("REG_EXPAND_SZ %SystemRoot%\\my tools;C:\\b;C:\\Users\\me\\.local\\bin", path(key));
			}
			said(0, List.of("reg.exe", "add", "HKCU\\" + key, "/v", "Path", "/t", "REG_EXPAND_SZ", "/d", "%SystemRoot%\\bin\\;C:\\b", "/f"));
			WindowsInstall.addToPath(Path.of(System.getenv("SystemRoot"), "bin"), key);
			assertEquals("REG_EXPAND_SZ %SystemRoot%\\bin\\;C:\\b", path(key), "there already, by another spelling");
		} finally {
			said(0, List.of("reg.exe", "delete", "HKCU\\" + key, "/f"));
		}
	}

	private static String path(String key) throws Exception {
		String line = said(0, List.of("reg.exe", "query", "HKCU\\" + key, "/v", "Path")).lines().filter(l -> l.contains("REG_")).findFirst().orElseThrow();
		return line.strip().replaceFirst("^Path\\s+(\\S+)\\s+", "$1 ");
	}
}
