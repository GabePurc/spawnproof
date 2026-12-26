package io.github.gabepurc.spawnproof.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Reading a game's command line back on Windows, which has it as one line. */
class WindowsCommandLinesTest {
	@Test
	void aCommandLineComesApartAsTheProgramReadsIt() {
		assertEquals(List.of("C:\\Program Files\\java.exe", "-Xmx2G", "-Da=b c", "Main"),
			WindowsCommandLines.words("\"C:\\Program Files\\java.exe\" -Xmx2G  \"-Da=b c\" Main "));
		assertEquals(List.of("say \"hi\"", "", "C:\\dir\\", "a\\b"), WindowsCommandLines.words("\"say \\\"hi\\\"\" \"\" \"C:\\dir\\\\\" a\\b"));
		assertEquals(List.of(), WindowsCommandLines.words(""));
	}

	/** Started with the arguments it's given, so its command line can be asked for. */
	public static final class Sleeper {
		public static void main(String[] args) throws InterruptedException {
			Thread.sleep(60_000);
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void whatWindowsTellsIsWhatTheProgramWasStartedWith() throws IOException {
		List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(), "-cp",
			System.getProperty("java.class.path"), Sleeper.class.getName()));
		List<String> tricky = List.of("a space", "caf\u00e9 \u96ea", "a \"quoted\" word", "ends in\\", "\"", "C:\\a\\b", "x=1;y=2", "%PATH%", "a&b");
		tricky.forEach(arg -> command.add(WindowsCommandLines.escaped(arg)));
		Process sleeper = new ProcessBuilder(command).start();
		try {
			List<String> words = WindowsCommandLines.words(HangWatch.commandLine(sleeper.toHandle()));
			assertEquals(tricky, words.subList(words.size() - tricky.size(), words.size()));
			assertEquals(command.get(0), words.get(0));
		} finally {
			sleeper.destroyForcibly();
		}
	}
}
