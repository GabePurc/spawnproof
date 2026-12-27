package io.github.gabepurc.spawnproof.cli;

import io.github.gabepurc.spawnproof.client.DaemonStarter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** The {@code spawnproof} command on Windows: what {@code spawnproof install} writes, and the PATH it's found on. */
final class WindowsInstall {
	/** Where Windows keeps a user's own environment variables, in the registry under their settings. */
	static final String ENVIRONMENT = "Environment";

	private WindowsInstall() {}

	/**
	 * Writes the command into {@code bin}: {@code spawnproof.cmd} for cmd and PowerShell, and {@code spawnproof}, a shell
	 * script, for Git Bash, which only finds a .cmd by its full name. (The other two pass over a file with no extension.)
	 */
	static void writeCommand(Path bin, Path jar) throws IOException {
		Files.createDirectories(bin);
		String main = Main.class.getName();
		String java = DaemonStarter.java();
		write(bin.resolve("spawnproof.cmd"), "@rem Written by `spawnproof install`.\r\n"
			+ "@\"" + inCmd(java) + "\" -cp \"" + inCmd(jar.toString()) + "\" " + main + " %*\r\n");
		// Java writes to a pipe in Windows' old character set, and what reads one here expects UTF-8.
		write(bin.resolve("spawnproof"), "#!/bin/sh\n# Written by `spawnproof install`, for Git Bash.\n"
			+ "out= err=\n"
			+ "[ -t 1 ] || out='-Dstdout.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8'\n"
			+ "[ -t 2 ] || err='-Dstderr.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8'\n"
			+ "exec " + inShell(java) + " $out $err -cp " + inShell(jar.toString()) + " " + main + " \"$@\"\n");
	}

	/** (Only when it changes: cmd reads a .cmd as it goes, and this may be the one that's running.) */
	private static void write(Path file, String text) throws IOException {
		if (!Files.isRegularFile(file) || !Files.readString(file).equals(text)) Files.writeString(file, text);
	}

	/**
	 * A path as a .cmd has it. The user's folder is left to its variable where it can be: cmd reads the file in the console's
	 * old character set, which would garble a name like Zoë.
	 */
	static String inCmd(String path) {
		for (String variable : List.of("LOCALAPPDATA", "USERPROFILE")) {
			String folder = System.getenv(variable);
			if (folder != null && !folder.isBlank() && path.toLowerCase().startsWith(folder.toLowerCase() + "\\")) {
				return "%" + variable + "%" + path.substring(folder.length()).replace("%", "%%");
			}
		}
		return path.replace("%", "%%");
	}

	private static String inShell(String path) {
		return "'" + path.replace('\\', '/').replace("'", "'\\''") + "'";
	}

	/** Whether this process's own PATH has the folder: the terminal it was started from finds the command already. */
	static boolean onPath(Path dir, String path) {
		for (String entry : String.valueOf(path).split(";")) {
			if (withoutSlash(entry.replace("\"", "")).equalsIgnoreCase(withoutSlash(dir.toString()))) return true;
		}
		return false;
	}

	private static String withoutSlash(String folder) {
		return folder.strip().replaceAll("[\\\\/]+$", "");
	}

	/**
	 * Adds the folder to the end of the user's PATH, for every terminal opened from now on. What's there is kept as it's
	 * written, variables and all, which is why it isn't left to setx: that writes them out, and cuts a long PATH short. Does
	 * nothing if it's there already. {@code key} is where the user's variables are ({@link #ENVIRONMENT}).
	 */
	static void addToPath(Path dir, String key) throws IOException {
		String script = String.join("\n",
			"$ErrorActionPreference = 'Stop'",
			"$key = [Microsoft.Win32.Registry]::CurrentUser.CreateSubKey($env:SPAWNPROOF_KEY)",
			"$path = [string] $key.GetValue('Path', '', 'DoNotExpandEnvironmentNames')",
			"foreach ($entry in $path -split ';') {",
			"  if ([Environment]::ExpandEnvironmentVariables($entry).TrimEnd('\\') -eq $env:SPAWNPROOF_BIN) { exit 0 }",
			"}",
			"$kind = 'ExpandString'",
			"if ($key.GetValueNames() -contains 'Path') { $kind = $key.GetValueKind('Path') }",
			"$key.SetValue('Path', ($path.TrimEnd(';') + ';' + $env:SPAWNPROOF_BIN).TrimStart(';'), $kind)",
			// Tells the programs that are running, Explorer above all, which new terminals get their PATH from. (There's no such
			// variable to delete. Windows is told that something changed all the same.)
			"[Environment]::SetEnvironmentVariable('SPAWNPROOF_KEY', $null, 'User')");
		ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script).redirectErrorStream(true);
		pb.environment().put("SPAWNPROOF_KEY", key);
		pb.environment().put("SPAWNPROOF_BIN", withoutSlash(dir.toString()));
		Path said = Files.createTempFile("spawnproof", ".txt");
		try {
			Process p = pb.redirectOutput(said.toFile()).start();
			p.getOutputStream().close();
			if (!p.waitFor(60, TimeUnit.SECONDS)) {
				p.destroyForcibly().waitFor();
				throw new IOException("PowerShell didn't answer");
			}
			if (p.exitValue() != 0) throw new IOException(new String(Files.readAllBytes(said), StandardCharsets.UTF_8).lines().findFirst().orElse("PowerShell couldn't"));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted");
		} finally {
			Files.deleteIfExists(said);
		}
	}
}
