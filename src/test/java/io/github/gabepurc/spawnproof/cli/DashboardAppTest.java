package io.github.gabepurc.spawnproof.cli;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Fetching the dashboard app from a release. A server here stands in for GitHub's releases, answering as GitHub does: a
 * release's file is a redirect to where it's kept.
 */
class DashboardAppTest {
	@TempDir
	Path temp;
	private HttpServer github;
	private String oldHome;

	@BeforeEach
	void setUp() throws IOException {
		oldHome = System.getProperty("user.home");
		System.setProperty("user.home", temp.resolve("me").toString());
		System.setProperty("spawnproof.home", temp.resolve("spawnproof").toString());
		github = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		github.createContext("/releases/download/v9.9.9/", exchange -> {
			exchange.getResponseHeaders().add("Location", "/kept/" + exchange.getRequestURI().getPath().replaceAll(".*/", ""));
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		github.createContext("/kept/", exchange -> {
			byte[] app = ("the app, as " + exchange.getRequestURI().getPath().replaceAll(".*/", "")).getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, app.length);
			exchange.getResponseBody().write(app);
			exchange.close();
		});
		// Any other release has no such file.
		github.createContext("/", exchange -> {
			exchange.sendResponseHeaders(404, -1);
			exchange.close();
		});
		github.start();
		System.setProperty("spawnproof.releases", "http://127.0.0.1:" + github.getAddress().getPort() + "/releases");
	}

	@AfterEach
	void tearDown() {
		github.stop(0);
		System.setProperty("user.home", oldHome);
		System.clearProperty("spawnproof.home");
		System.clearProperty("spawnproof.releases");
	}

	/** The fetching tests put an AppImage in place, which is what this machine has to be the kind for. */
	private static void assumeLinuxOnIntel() {
		assumeTrue(DashboardApp.forMachine("9.9.9", System.getProperty("os.name"), System.getProperty("os.arch")) != null
			&& System.getProperty("os.name").toLowerCase().startsWith("linux"));
	}

	private static PrintStream nowhere() {
		return new PrintStream(new ByteArrayOutputStream());
	}

	@Test
	void eachMachineHasItsFileOnARelease() {
		assertEquals(new DashboardApp.Download("spawnproof-dashboard-0.5.0-linux-x86_64.AppImage", DashboardApp.Kind.APPIMAGE),
			DashboardApp.forMachine("0.5.0", "Linux", "amd64"));
		// One app serves both kinds of Mac.
		DashboardApp.Download mac = new DashboardApp.Download("spawnproof-dashboard-0.5.0-macos.app.tar.gz", DashboardApp.Kind.MAC_APP);
		assertEquals(mac, DashboardApp.forMachine("0.5.0", "Mac OS X", "aarch64"));
		assertEquals(mac, DashboardApp.forMachine("0.5.0", "Mac OS X", "x86_64"));
		assertNull(DashboardApp.forMachine("0.5.0", "Linux", "aarch64"), "releases have no Linux app for ARM yet");
		assertNull(DashboardApp.forMachine("0.5.0", "Windows 11", "amd64"));
	}

	@Test
	void onlyAReleasedVersionHasAnAppToFetch() {
		assertTrue(DashboardApp.released("0.5.0"));
		assertFalse(DashboardApp.released("0.5.0-SNAPSHOT"));
		IOException e = assertThrows(IOException.class, () -> DashboardApp.fetch("0.5.0-SNAPSHOT", nowhere()));
		assertTrue(e.getMessage().contains("hasn't been released") && e.getMessage().contains("cargo build --release"), e.getMessage());
		assertNull(DashboardApp.fetchedVersion());
	}

	@Test
	void theAppIsFetchedIntoPlaceReadyToRun() throws IOException {
		assumeLinuxOnIntel();
		assertNull(DashboardApp.fetchedVersion());
		Path app = DashboardApp.fetch("9.9.9", nowhere());
		assertEquals(temp.resolve("me/.local/bin/spawnproof-dashboard"), app);
		assertEquals("the app, as spawnproof-dashboard-9.9.9-linux-x86_64.AppImage", Files.readString(app));
		assertTrue(Files.isExecutable(app));
		assertEquals("9.9.9", DashboardApp.fetchedVersion(), "so a later install knows to bring it up to date");
		try (Stream<Path> beside = Files.list(app.getParent())) {
			assertEquals(List.of(app), beside.toList(), "nothing half fetched is left beside it");
		}
		assertTrue(DashboardApp.places().contains(app), "where spawnproof dashboard looks");
	}

	@Test
	void aReleaseWithoutTheAppSaysSoAndLeavesTheOldOne() throws IOException {
		assumeLinuxOnIntel();
		Path app = DashboardApp.fetch("9.9.9", nowhere());
		IOException e = assertThrows(IOException.class, () -> DashboardApp.fetch("9.9.8", nowhere()));
		assertTrue(e.getMessage().contains("has no spawnproof-dashboard-9.9.8-linux-x86_64.AppImage"), e.getMessage());
		assertTrue(e.getMessage().contains("/releases/tag/v9.9.8"), "where to look instead: " + e.getMessage());
		assertEquals("the app, as spawnproof-dashboard-9.9.9-linux-x86_64.AppImage", Files.readString(app));
		assertEquals("9.9.9", DashboardApp.fetchedVersion());
		try (Stream<Path> beside = Files.list(app.getParent())) {
			assertEquals(List.of(app), beside.toList());
		}
	}

	@Test
	void whenGitHubCantBeReachedItSaysWhereToGetTheAppByHand() {
		assumeLinuxOnIntel();
		github.stop(0);
		IOException e = assertThrows(IOException.class, () -> DashboardApp.fetch("9.9.9", nowhere()));
		assertTrue(e.getMessage().startsWith("couldn't fetch the dashboard app from "), e.getMessage());
		assertTrue(e.getMessage().contains("/releases/tag/v9.9.9"), e.getMessage());
	}
}
