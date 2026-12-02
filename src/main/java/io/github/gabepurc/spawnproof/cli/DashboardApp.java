package io.github.gabepurc.spawnproof.cli;

import io.github.gabepurc.spawnproof.Dirs;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The dashboard app as each release carries it: which of a release's files is this machine's, where
 * {@code spawnproof install --dashboard} puts it, and where {@code spawnproof dashboard} then finds it.
 *
 * <p>The release workflow builds the app (see {@code .github/workflows/dashboard-app.yml}) and names its files; the names
 * here are the same ones. Linux gets the AppImage, which is one file that runs as it is, so it goes in
 * {@code ~/.local/bin} as {@code spawnproof-dashboard}. macOS gets the app itself, packed, which goes in
 * {@code ~/Applications}. Fetched this way the macOS app opens without being allowed in System Settings first: that's asked
 * of what a browser downloaded, and the release's .dmg is for those who'd rather do that.
 */
final class DashboardApp {
	private static final String RELEASES = "https://github.com/GabePurc/spawnproof/releases";
	/** The app's own file in a macOS app, from the app's folder. */
	private static final String IN_MAC_APP = "Contents/MacOS/spawnproof-dashboard";

	private DashboardApp() {}

	/** How a release's file becomes the app on this machine. */
	enum Kind {
		/** One file that runs as it is. */
		APPIMAGE,
		/** Spawnproof.app, packed as a .tar.gz. */
		MAC_APP
	}

	/** A release's file for a machine. */
	record Download(String file, Kind kind) {}

	/** The file a release has for a machine ({@code os.name} and {@code os.arch}), or null when releases have none for it. */
	static Download forMachine(String version, String os, String arch) {
		String system = os.toLowerCase();
		boolean intel = arch.equals("amd64") || arch.equals("x86_64");
		if (system.startsWith("linux") && intel) return new Download("spawnproof-dashboard-" + version + "-linux-x86_64.AppImage", Kind.APPIMAGE);
		// One app for both kinds of Mac.
		if (system.startsWith("mac")) return new Download("spawnproof-dashboard-" + version + "-macos.app.tar.gz", Kind.MAC_APP);
		return null;
	}

	/** Whether this version is one that was released: a build of what main is working towards isn't on GitHub's releases. */
	static boolean released(String version) {
		return version.matches("\\d+\\.\\d+\\.\\d+");
	}

	/** A release's page, where its files can be downloaded by hand; for a version that wasn't released, the list of those that were. */
	static String releasePage(String version) {
		return released(version) ? RELEASES + "/tag/v" + version : RELEASES;
	}

	/** Where releases are fetched from. The tests point {@code spawnproof.releases} at a server of their own. */
	private static String releases() {
		String set = System.getProperty("spawnproof.releases");
		return set == null || set.isBlank() ? RELEASES : set;
	}

	private static Path home() {
		return Path.of(System.getProperty("user.home"));
	}

	/** Where the fetched app goes on this machine. */
	static Path place(Kind kind) {
		return kind == Kind.MAC_APP ? home().resolve("Applications/Spawnproof.app") : home().resolve(".local/bin/spawnproof-dashboard");
	}

	/** Where {@code spawnproof dashboard} looks for the app beyond the PATH: where install puts it, and where a .dmg's goes. */
	static List<Path> places() {
		List<Path> places = new ArrayList<>(List.of(home().resolve(".local/bin/spawnproof-dashboard")));
		if (Dirs.isMac()) {
			places.add(home().resolve("Applications/Spawnproof.app").resolve(IN_MAC_APP));
			places.add(Path.of("/Applications/Spawnproof.app").resolve(IN_MAC_APP));
		}
		return places;
	}

	/** Which version's app install fetched last, kept so a later install brings it up to date; null if it never fetched one. */
	static String fetchedVersion() {
		try {
			return Files.readString(marker(), StandardCharsets.UTF_8).strip();
		} catch (IOException e) {
			return null;
		}
	}

	private static Path marker() {
		return Dirs.state().resolve("dashboard-app.version");
	}

	/**
	 * Fetches this version's app for this machine from its release and puts it in place, over an earlier one. Returns the
	 * file {@code spawnproof dashboard} runs. What goes wrong is said so that it can be acted on.
	 */
	static Path fetch(String version, PrintStream out) throws IOException {
		String os = System.getProperty("os.name", "");
		String arch = System.getProperty("os.arch", "");
		if (!released(version)) {
			throw new IOException("this is Spawnproof " + version + ", which hasn't been released, so there's no dashboard app to fetch for it. "
				+ "Build it from the clone this jar came from: in dashboard/, run `cargo build --release`, then copy "
				+ "target/release/spawnproof-dashboard to ~/.local/bin");
		}
		Download download = forMachine(version, os, arch);
		if (download == null) {
			throw new IOException("releases don't carry the dashboard app for this machine yet (" + os + ", " + arch + "). It can be built from a "
				+ "clone of Spawnproof: in dashboard/, run `cargo build --release`");
		}
		Path place = place(download.kind());
		Files.createDirectories(place.getParent());
		URI from = URI.create(releases() + "/download/v" + version + "/" + download.file());
		out.println("Fetching " + download.file() + " from Spawnproof " + version + "'s release…");
		// Beside where it goes, so that putting it in place is a rename: the app is never half there.
		Path part = Files.createTempFile(place.getParent(), ".spawnproof-dashboard-", ".part");
		try {
			download(from, part, download, version);
			if (download.kind() == Kind.APPIMAGE) {
				Files.setPosixFilePermissions(part, PosixFilePermissions.fromString("rwxr-xr-x"));
				Files.move(part, place, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} else {
				unpackMacApp(part, place);
			}
		} finally {
			Files.deleteIfExists(part);
		}
		Files.createDirectories(marker().getParent());
		Files.writeString(marker(), version + "\n", StandardCharsets.UTF_8);
		return download.kind() == Kind.MAC_APP ? place.resolve(IN_MAC_APP) : place;
	}

	private static void download(URI from, Path to, Download download, String version) throws IOException {
		// GitHub answers a release's file with a redirect to where it's kept.
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();
		HttpResponse<Path> response;
		try {
			response = http.send(HttpRequest.newBuilder(from).timeout(Duration.ofMinutes(10)).GET().build(), HttpResponse.BodyHandlers.ofFile(to));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("fetching the dashboard app was interrupted");
		} catch (IOException e) {
			throw new IOException("couldn't fetch the dashboard app from " + from + " (" + (e.getMessage() != null ? e.getMessage()
				: "it couldn't be reached") + "). It can also be downloaded by hand from " + releasePage(version));
		}
		if (response.statusCode() == 404) {
			throw new IOException("Spawnproof " + version + "'s release has no " + download.file() + ": see what it has at " + releasePage(version)
				+ " (releases carry the dashboard app from 0.5.0 on)");
		}
		if (response.statusCode() != 200) {
			throw new IOException("couldn't fetch the dashboard app: GitHub answered " + response.statusCode() + " for " + from);
		}
	}

	/** Unpacks Spawnproof.app beside where it goes, then swaps it in for the one that was there. */
	private static void unpackMacApp(Path packed, Path place) throws IOException {
		Path unpacked = Files.createTempDirectory(place.getParent(), ".spawnproof-dashboard-");
		try {
			Process tar = new ProcessBuilder("/usr/bin/tar", "-xzf", packed.toString(), "-C", unpacked.toString()).redirectErrorStream(true).start();
			String said = new String(tar.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
			int exit;
			try {
				exit = tar.waitFor();
			} catch (InterruptedException e) {
				tar.destroy();
				Thread.currentThread().interrupt();
				throw new IOException("unpacking the dashboard app was interrupted");
			}
			if (exit != 0) throw new IOException("couldn't unpack the dashboard app (tar: " + said + ")");
			Path app = unpacked.resolve("Spawnproof.app");
			if (!Files.isRegularFile(app.resolve(IN_MAC_APP))) throw new IOException("the file fetched isn't the dashboard app: there's no Spawnproof.app in it");
			deleteTree(place);
			Files.move(app, place);
		} finally {
			deleteTree(unpacked);
		}
	}

	private static void deleteTree(Path dir) throws IOException {
		if (!Files.exists(dir)) return;
		Files.walkFileTree(dir, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.delete(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
				Files.delete(d);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
