package io.github.gabepurc.spawnproof;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Where test games' windows go on Windows: a desktop of their own, beside the one you see. Windows draws on it as on any
 * other, with the graphics card, but it's never shown, and nothing on it can take the keyboard or the mouse.
 *
 * <p>A program is put on a desktop as it's started, by whoever starts it, and Java has no way to ask for one. So a small
 * program does it. It's compiled here, the first time it's needed, by the C# compiler that's part of Windows. When that
 * can't be done, games open their windows as they always did.
 */
public final class HiddenDesktop {
	/** The desktop's name. Everyone's games share it, and Windows clears it away when the last one closes. */
	public static final String NAME = "Spawnproof";
	private static final String PROGRAM = "spawnproof-hidden.exe";
	/** Not called java, so it isn't taken for the game's JVM. */
	private static final String JAVA = "spawnproof-java.exe";
	/** Why the program can't be had, once that's been found out: it isn't tried again for every game. */
	private static String problem;

	private HiddenDesktop() {}

	/**
	 * The program: {@code <program> <desktop> <command...>} runs a command on that desktop and ends with its exit code. If the
	 * program is stopped, so is the command. {@code <program> --check} tries to open the desktop, and says which one it was
	 * itself started on.
	 *
	 * <p>{@code <program> <desktop> --for-parent <word>} runs the command that whatever started it was itself started with, less
	 * any word that ends in that one: that's how a game's own java hands over to it ({@code GameStandIn}).
	 */
	public static synchronized Path program() throws IOException {
		if (problem != null) throw new IOException(problem);
		Path program = folder("").resolve(PROGRAM);
		if (Files.isRegularFile(program)) return program;
		try {
			return install(program.getParent(), temp -> {
				compile(temp.resolve(PROGRAM));
				run(temp, List.of(temp.resolve(PROGRAM).toString(), "--check"), "it was made, but doesn't run here");
			}).resolve(PROGRAM);
		} catch (IOException e) {
			problem = e.getMessage();
			throw e;
		}
	}

	/**
	 * A stand-in for {@code realJava}, for what takes a java to start but not a whole command. While the daemon says there's
	 * a hidden display, what it starts goes there; otherwise it's just the real java.
	 */
	public static synchronized Path java(Path realJava) throws IOException {
		Path program = program();
		String settings = realJava + "\n" + Dirs.displayFile() + "\n";
		return install(folder(settings), temp -> {
			Files.copy(program, temp.resolve(JAVA));
			Files.writeString(temp.resolve(JAVA + ".txt"), settings);
		}).resolve(JAVA);
	}

	/** Whether a process is only what {@link #java} started a game with, and not the game. */
	public static boolean isStandIn(ProcessHandle process) {
		return process.info().command().orElse("").endsWith(JAVA);
	}

	/** Named by all that makes it what it is, so what's there never has to change: a running game holds it open. */
	private static Path folder(String settings) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest((SOURCE + settings).getBytes(StandardCharsets.UTF_8));
			return Dirs.state().resolve("launchers").resolve(HexFormat.of().formatHex(hash, 0, 8));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private interface Filling {
		void fill(Path folder) throws IOException;
	}

	/** Fills a folder on the side and puts it in place whole, as other builds may be looking for it, or making it too. */
	private static Path install(Path folder, Filling filling) throws IOException {
		if (Files.isDirectory(folder)) return folder;
		Files.createDirectories(folder.getParent());
		Path temp = Files.createTempDirectory(folder.getParent(), "new");
		try {
			filling.fill(temp);
			Files.move(temp, folder);
		} catch (IOException e) {
			if (!Files.isDirectory(folder)) throw e;
		} finally {
			if (Files.isDirectory(temp)) {
				try (var files = Files.list(temp)) {
					for (Path file : (Iterable<Path>) files::iterator) Files.deleteIfExists(file);
				}
				Files.deleteIfExists(temp);
			}
		}
		return folder;
	}

	private static void compile(Path program) throws IOException {
		String windows = System.getenv("SystemRoot");
		Path compiler = null;
		for (String kind : List.of("FrameworkArm64", "Framework64", "Framework")) {
			Path candidate = Path.of(windows != null ? windows : "C:\\Windows", "Microsoft.NET", kind, "v4.0.30319", "csc.exe");
			if (compiler == null && Files.isRegularFile(candidate)) compiler = candidate;
		}
		if (compiler == null) throw new IOException("Windows' own C# compiler (.NET Framework 4) isn't there");
		Path source = program.resolveSibling("source.cs");
		Files.writeString(source, SOURCE);
		run(program.getParent(), List.of(compiler.toString(), "-nologo", "-optimize", "-out:" + program, source.toString()), "it didn't compile");
	}

	private static void run(Path folder, List<String> command, String otherwise) throws IOException {
		Path said = folder.resolve("said.txt");
		Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(said.toFile()).start();
		try {
			p.getOutputStream().close();
			if (!p.waitFor(30, TimeUnit.SECONDS)) {
				p.destroyForcibly().waitFor();
				throw new IOException(otherwise + ": no answer in 30 seconds");
			}
		} catch (InterruptedException e) {
			p.destroyForcibly();
			Thread.currentThread().interrupt();
			throw new IOException("interrupted");
		}
		if (p.exitValue() != 0) {
			throw new IOException(otherwise + ": " + new String(Files.readAllBytes(said), StandardCharsets.UTF_8).strip());
		}
	}

	/** (C# 5, which is as far as Windows' own compiler goes.) */
	private static final String SOURCE = """
		// Written by Spawnproof: runs a test game on a desktop that isn't shown.
		using System;
		using System.ComponentModel;
		using System.IO;
		using System.Runtime.InteropServices;
		using System.Text;

		static class Hidden {
			static int Main(string[] args) {
				try {
					if (args.Length == 1 && args[0] == "--check") {
						Open("Spawnproof");
						Console.WriteLine(Current());
						return 0;
					}
					string rest = AfterFirst(Environment.CommandLine);
					string settings = System.Reflection.Assembly.GetExecutingAssembly().Location + ".txt";
					if (args.Length == 3 && args[1] == "--for-parent") return ForParent(args[0], args[2]);
					if (!File.Exists(settings)) return Run(args[0], AfterFirst(rest), IntPtr.Zero);
					// Standing in for a java: which one, and the file that names the hidden display while there is one.
					string[] lines = File.ReadAllLines(settings);
					string desktop = File.Exists(lines[1]) ? File.ReadAllText(lines[1]).Trim() : "";
					return Run(desktop, "\\"" + lines[0] + "\\" " + rest, IntPtr.Zero);
				} catch (Exception e) {
					Console.Error.WriteLine("[spawnproof] couldn't start the game: " + e.Message);
					return 1;
				}
			}

			static int ForParent(string desktop, string without) {
				var self = new ProcessBasics();
				int size;
				NtQueryInformationProcess(new IntPtr(-1), 0, ref self, Marshal.SizeOf(self), out size);
				IntPtr parent = OpenProcess(0x101000 /* wait for it, and ask about it */, false, self.parent.ToInt32());
				if (parent == IntPtr.Zero) throw new Win32Exception();
				string rest = CommandLine(parent);
				var command = new StringBuilder();
				while (rest != "") {
					string after = AfterFirst(rest);
					string word = rest.Substring(0, rest.Length - after.Length);
					if (!word.TrimEnd(' ', '\\t', '"').EndsWith(without)) command.Append(word);
					rest = after;
				}
				return Run(desktop, command.ToString(), parent);
			}

			static string CommandLine(IntPtr process) {
				int size;
				NtQueryInformationProcess(process, 60, IntPtr.Zero, 0, out size);
				IntPtr answer = Marshal.AllocHGlobal(size);
				if (NtQueryInformationProcess(process, 60, answer, size, out size) != 0) throw new IOException("Windows didn't tell its command line");
				// (A length in bytes, then where the text is.)
				return Marshal.PtrToStringUni(Marshal.ReadIntPtr(answer, IntPtr.Size), (ushort) Marshal.ReadInt16(answer) / 2).Trim();
			}

			/** Runs it to its end, or until {@code until} is gone, if that's given. */
			static int Run(string desktop, string command, IntPtr until) {
				if (desktop != "") {
					try {
						Open(desktop);
					} catch (Win32Exception e) {
						Console.Error.WriteLine("[spawnproof] no hidden desktop, so the game's window shows: " + e.Message);
						desktop = "";
					}
				}
				// Ctrl+C reaches the game too, which has its own way of stopping: this waits for it.
				SetConsoleCtrlHandler(IgnoreCtrlC, true);
				var start = new StartupInfo();
				start.size = Marshal.SizeOf(start);
				start.desktop = desktop == "" ? null : desktop;
				start.flags = 0x100; // Its input and output are this one's.
				start.input = GetStdHandle(-10);
				start.output = GetStdHandle(-11);
				start.error = GetStdHandle(-12);
				ProcessInfo game;
				if (!CreateProcess(null, new StringBuilder(command), IntPtr.Zero, IntPtr.Zero, true, 0x4 /* not running yet */, IntPtr.Zero, null, ref start, out game))
					throw new Win32Exception();
				// Stopping a program on Windows leaves what it started running. This ties the game to this one, and only the
				// game: what that starts is its own affair, as it would be without this in between.
				var limits = new JobLimits();
				limits.flags = 0x2000 | 0x1000;
				IntPtr job = CreateJobObject(IntPtr.Zero, null);
				SetInformationJobObject(job, 9, ref limits, Marshal.SizeOf(limits));
				AssignProcessToJobObject(job, game.process);
				ResumeThread(game.thread);
				if (until == IntPtr.Zero) WaitForSingleObject(game.process, 0xffffffff);
				else WaitForMultipleObjects(2, new IntPtr[] {game.process, until}, false, 0xffffffff);
				int code;
				GetExitCodeProcess(game.process, out code);
				return code;
			}

			/** Opens the desktop, making it if it isn't there. It's kept open until this program ends. */
			static void Open(string name) {
				if (CreateDesktop(name, IntPtr.Zero, IntPtr.Zero, 0, 0x10000000, IntPtr.Zero) == IntPtr.Zero) throw new Win32Exception();
			}

			/** The desktop this program was started on. */
			static string Current() {
				var name = new StringBuilder(256);
				int needed;
				GetUserObjectInformation(GetThreadDesktop(GetCurrentThreadId()), 2, name, name.Capacity * 2, out needed);
				return name.ToString();
			}

			/** A command line without its first word. The rest is passed on as it is, quotes and all. */
			static string AfterFirst(string line) {
				int i = 0;
				bool quoted = false;
				int slashes = 0;
				for (; i < line.Length && (quoted || !char.IsWhiteSpace(line[i])); i++) {
					// (A quote after an odd number of backslashes is part of the word.)
					if (line[i] == '"' && slashes % 2 == 0) quoted = !quoted;
					slashes = line[i] == '\\\\' ? slashes + 1 : 0;
				}
				return line.Substring(i).TrimStart();
			}

			delegate bool CtrlHandler(int kind);
			static readonly CtrlHandler IgnoreCtrlC = delegate(int kind) { return kind <= 1; };

			[StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
			struct StartupInfo {
				public int size;
				public string reserved, desktop, title;
				public int x, y, width, height, columns, rows, fill, flags;
				public short show, reservedSize;
				public IntPtr reservedBytes, input, output, error;
			}

			[StructLayout(LayoutKind.Sequential)]
			struct ProcessInfo {
				public IntPtr process, thread;
				public int processId, threadId;
			}

			[StructLayout(LayoutKind.Sequential)]
			struct ProcessBasics {
				public IntPtr exitStatus, environment, affinity, priority, id, parent;
			}

			[StructLayout(LayoutKind.Sequential)]
			struct JobLimits {
				public long processTime, jobTime;
				public int flags;
				public UIntPtr leastMemory, mostMemory;
				public int processes;
				public UIntPtr affinity;
				public int priority, scheduling;
				public ulong reads, writes, others, bytesRead, bytesWritten, bytesOther;
				public UIntPtr processMemory, jobMemory, peakProcessMemory, peakJobMemory;
			}

			[DllImport("user32", CharSet = CharSet.Unicode, SetLastError = true)]
			static extern IntPtr CreateDesktop(string name, IntPtr device, IntPtr mode, int flags, uint access, IntPtr security);
			[DllImport("user32")]
			static extern IntPtr GetThreadDesktop(int thread);
			[DllImport("user32", CharSet = CharSet.Unicode)]
			static extern bool GetUserObjectInformation(IntPtr handle, int what, StringBuilder into, int size, out int needed);
			[DllImport("kernel32")]
			static extern int GetCurrentThreadId();
			[DllImport("kernel32", CharSet = CharSet.Unicode, SetLastError = true)]
			static extern bool CreateProcess(string program, StringBuilder command, IntPtr processSecurity, IntPtr threadSecurity, bool inherit, int flags,
				IntPtr environment, string folder, ref StartupInfo start, out ProcessInfo started);
			[DllImport("kernel32", CharSet = CharSet.Unicode)]
			static extern IntPtr CreateJobObject(IntPtr security, string name);
			[DllImport("kernel32")]
			static extern bool SetInformationJobObject(IntPtr job, int what, ref JobLimits limits, int size);
			[DllImport("kernel32")]
			static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
			[DllImport("kernel32")]
			static extern int ResumeThread(IntPtr thread);
			[DllImport("kernel32")]
			static extern uint WaitForSingleObject(IntPtr handle, uint millis);
			[DllImport("kernel32")]
			static extern uint WaitForMultipleObjects(int count, IntPtr[] handles, bool all, uint millis);
			[DllImport("kernel32", SetLastError = true)]
			static extern IntPtr OpenProcess(int access, bool inherit, int id);
			[DllImport("ntdll")]
			static extern int NtQueryInformationProcess(IntPtr process, int what, ref ProcessBasics answer, int size, out int needed);
			[DllImport("ntdll")]
			static extern int NtQueryInformationProcess(IntPtr process, int what, IntPtr answer, int size, out int needed);
			[DllImport("kernel32")]
			static extern bool GetExitCodeProcess(IntPtr process, out int code);
			[DllImport("kernel32")]
			static extern IntPtr GetStdHandle(int which);
			[DllImport("kernel32")]
			static extern bool SetConsoleCtrlHandler(CtrlHandler handler, bool add);
		}
		""";
}
