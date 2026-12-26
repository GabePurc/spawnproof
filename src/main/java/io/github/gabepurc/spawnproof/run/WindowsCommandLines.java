package io.github.gabepurc.spawnproof.run;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The command lines of Java processes on Windows, which Java itself doesn't tell there. Windows does, through PowerShell.
 * That takes about half a second, so each process is asked about once, the first time it's seen, and several together.
 *
 * <p>Asking from outside works for a game frozen before it could run any code of ours, on whatever Java it runs.
 */
final class WindowsCommandLines {
	private static final long ANSWER_WITHIN_SECONDS = 20;
	/** After this many questions in a row with no answer, this machine isn't going to give one. */
	private static final int TRIES = 3;

	/** A process: its number alone may be given to another once it has ended. */
	private record Id(long pid, Instant started) {
		static Id of(ProcessHandle p) {
			return new Id(p.pid(), p.info().startInstant().orElse(null));
		}
	}

	private static final Map<Id, String> known = new HashMap<>();
	private static int unanswered;

	private WindowsCommandLines() {}

	/** The command line of each of these that is a Java process and that Windows told of. */
	static synchronized Map<ProcessHandle, String> of(Collection<ProcessHandle> processes) {
		Map<ProcessHandle, Id> java = new HashMap<>();
		List<Id> unknown = new ArrayList<>();
		for (ProcessHandle p : processes) {
			if (!Hangs.isJava(p)) continue;
			Id id = Id.of(p);
			java.put(p, id);
			if (!known.containsKey(id)) unknown.add(id);
		}
		if (!unknown.isEmpty() && unanswered < TRIES) {
			Map<Long, String> answer = ask(unknown.stream().map(Id::pid).toList());
			if (answer == null) {
				unanswered++;
			} else {
				unanswered = 0;
				// (One that's missing from the answer has ended, or isn't ours to know of. Either way it isn't asked about again.)
				for (Id id : unknown) known.put(id, answer.getOrDefault(id.pid(), ""));
			}
		}
		Map<ProcessHandle, String> found = new HashMap<>();
		java.forEach((p, id) -> {
			if (known.containsKey(id)) found.put(p, known.get(id));
		});
		known.keySet().removeIf(id -> ProcessHandle.of(id.pid()).isEmpty());
		return found;
	}

	/** Asks Windows for these processes' command lines. Null if it didn't answer. */
	private static Map<Long, String> ask(List<Long> pids) {
		String which = String.join(" or ", pids.stream().map(pid -> "ProcessId=" + pid).toList());
		// Base64, so that no code page comes between a path and its accents. No double quotes, which would need escaping.
		String script = "Get-CimInstance Win32_Process -Filter '" + which + "' -ErrorAction Stop | ForEach-Object { [string]$_.ProcessId + ' ' "
			+ "+ [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes([string]$_.CommandLine)) }";
		String windows = System.getenv("SystemRoot");
		Path powershell = Path.of(windows != null ? windows : "C:\\Windows", "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
		Path out = null;
		Process asked = null;
		try {
			out = Files.createTempFile("spawnproof-", ".txt");
			asked = new ProcessBuilder(powershell.toString(), "-NoProfile", "-NonInteractive", "-Command", script)
				.redirectOutput(out.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
			asked.getOutputStream().close();
			if (!asked.waitFor(ANSWER_WITHIN_SECONDS, TimeUnit.SECONDS) || asked.exitValue() != 0) return null;
			Map<Long, String> answer = new HashMap<>();
			for (String line : Files.readString(out, StandardCharsets.US_ASCII).lines().toList()) {
				int space = line.indexOf(' ');
				if (space < 0) continue;
				answer.put(Long.parseLong(line.substring(0, space)),
					new String(Base64.getDecoder().decode(line.substring(space + 1).trim()), StandardCharsets.UTF_8));
			}
			return answer;
		} catch (InterruptedException e) {
			// The watch is over. (Not the machine's failing, but the count starts again with the next answer.)
			Thread.currentThread().interrupt();
			return null;
		} catch (IOException | RuntimeException e) {
			return null;
		} finally {
			if (asked != null) asked.destroyForcibly();
			try {
				if (out != null) Files.deleteIfExists(out);
			} catch (IOException stillOpen) {
				// Left for Windows to clear out.
			}
		}
	}
}
