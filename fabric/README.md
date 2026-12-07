# Spawnproof for Fabric

The in-game half of Spawnproof: a small library a mod's client game tests are written with. It runs them, records every
check, and writes results that people, programs and CI can read. It also makes test games fast: their clock runs on drawn
frames, not real time.

Worlds, input, waiting for ticks and screenshots come from [its game API](#the-game-api), which is Fabric API's client
game test framework under Spawnproof's own name. Spawnproof adds what a test suite needs around them.

Version 0.5. Minecraft 26.3 on Fabric for now.

> This page describes Spawnproof as it is on `main`, which isn't released yet. The released 0.5.0 ran inside Fabric's own
> client game tests, with Fabric's types and a different set-up: see
> [its README](https://github.com/GabePurc/spawnproof/blob/v0.5.0/fabric/README.md), and
> [moving from 0.5.0](#moving-from-050) for what changes.

## What it does

- **Named checks that don't stop the test.** `t.check("hat drawn", ok)` records the check and goes on, so one run shows
  every check that fails, not only the first. `t.require(...)` is for the checks the rest of a test needs.
- **One test at a time, each on its own.** Every test runs in the same game, one after another. One that fails or throws is
  recorded and the next one runs.
- **Results for everyone.** In the game folder's `spawnproof/`:
  - `results.json`, for programs and AI agents.
  - `report.txt`, for people.
  - `junit.xml`, for CI.
  - `events.jsonl`, written as the run goes, so a crashed run still says how far it got.
  - The tests' screenshots and files.
- **Fast test games.** The game's clock counts drawn frames, so a test game runs as fast as the machine can draw, usually
  several times normal speed. It doesn't slow down when minimized or covered. It runs on the lowest settings, makes no
  sound and never grabs the cursor.
- **Plain tests run too.** A test written as a `ClientGameTest`, which is given the game and nothing else, runs inside
  Spawnproof as it is, so a mod can move its tests over one at a time.

## Setup

Spawnproof for Fabric is on Maven Central, which Loom builds already read. In the mod's build, Loom makes the test mod's
source set, and the test game is a run of its own:

```groovy
fabricApi {
	configureTests {
		createSourceSet = true
		modId = 'mymod-test'
		enableClientGameTests = false // Fabric's own client game tests: Spawnproof runs the game itself
	}
}

loom {
	runs {
		register('clientGameTest') {
			client()
			source sourceSets.gametest
			property 'spawnproof.gametest', 'true' // what makes it a test game
			runDir 'build/run/clientGameTest'
		}
	}
}

// A test game starts in an empty folder: the options and worlds the last run left would otherwise be where this one
// starts from.
def gameFolder = file('build/run/clientGameTest')
tasks.named('runClientGameTest') {
	doFirst {
		gameFolder.deleteDir()
		gameFolder.mkdirs()
	}
}

dependencies {
	gametestImplementation 'io.github.gabepurc:spawnproof-fabric:0.6.0-SNAPSHOT'
}
```

`./gradlew runClientGameTest` then runs the tests. The mod needs Fabric API in its test games, as most have anyway:
Spawnproof sends one message through its networking.

A game started for Fabric's own client game tests (`-Dfabric.client.gametest`) with Spawnproof's tests in it stops as it
starts and says why. Fabric's framework would find none of them and end as if all was well.

Until that version is released, run `./gradlew :fabric:publishToMavenLocal` in a clone of this repository, then depend on
`0.6.0-SNAPSHOT` from Maven Local:

```groovy
repositories {
	exclusiveContent {
		forRepository { mavenLocal() }
		filter { includeModule 'io.github.gabepurc', 'spawnproof-fabric' }
	}
}
```

## Writing a test

A test is a class that implements `SpawnproofTest`:

```java
public final class HatTest implements SpawnproofTest {
	@Override
	public void run(TestContext t) {
		ClientGameTestContext game = t.game();
		try (TestSingleplayerContext world = game.worldBuilder().create()) {
			t.section("A supporter wearing the hat");
			game.runOnClient(mc -> Supporters.addForTesting(mc.player.getUUID()));
			game.waitTicks(5);
			t.checkEqual("hat drawn in the chosen colour", "#8e2b2b", drawnColour(game));
			t.check("helmet still worn", game.computeOnClient(mc -> !mc.player.getItemBySlot(EquipmentSlot.HEAD).isEmpty()));
			t.screenshot("front");
		}
	}
}
```

List it in the test mod's `fabric.mod.json`, under `spawnproof`:

```json
"entrypoints": {
	"spawnproof": ["com.example.gametest.HatTest"]
}
```

Run it with `./gradlew runClientGameTest`.

### What a test can do

| | |
| --- | --- |
| `t.game()` | The game ([the game API](#the-game-api)): `worldBuilder()`, `waitTicks`, `runOnClient`, `computeOnClient`, `getInput()`, ... |
| `t.section(name)` | Starts a part of the test; the checks after it are listed under it |
| `t.check(name, ok)` | A check; the test goes on if it fails |
| `t.check(name, ok, detail)` | With what went wrong, recorded when it fails |
| `t.check(name, value, min, max)` | A number in a range; the value is recorded either way |
| `t.checkEqual(name, expected, actual)` | Two things equal; both recorded when not |
| `t.require(name, ok)` | A check the rest of the test needs: when it fails, the test stops |
| `t.fail(reason)` | Stops the test, failed |
| `t.note(format, args...)` | A line in the report |
| `t.screenshot(name)` | Saved as `screenshots/<test>/<name>.png` and listed with the results |
| `t.file(name)` | A file for the test's own output, in `files/<test>/` |
| `t.watchLog()` | Collects the log's warnings and errors until closed, to check for ones that shouldn't be there |
| `t.fastForward(ticks)` | Waits that many ticks with one frame drawn a tick, several times sooner ([fast-forwarding](#fast-forwarding)) |
| `t.fastForward()` | The same for anything that waits, until it's closed |
| `GameClock.nanos()` | The game's clock, for code that times itself between frames |
| `GameClock.ticks()`, `GameClock.frames()` | Client ticks and drawn frames so far, to count what a stretch took |

A test may also override:

- `name()`: the name it's picked by. By default it's the class name without `Test`: `HatTest` is `hat`.
- `tags()`: more names to pick it by.
- `runByDefault()`: `false` for a test that runs only when asked for by name or tag, such as a performance run.

A test must close every world and server it opens. Use try-with-resources. A test that leaves one open stops the run,
since the tests after it couldn't start clean.

### The game API

`t.game()` is a `ClientGameTestContext`, in `io.github.gabepurc.spawnproof.game`. It and the types around it
(`TestSingleplayerContext`, `TestInput`, `TestScreenshotOptions`, ...) are Fabric API's client game test framework
(`fabric-client-gametest-api-v1` 6.0.8), with Fabric's class names kept and only the package changed. What's written
about Fabric's holds for these.

Spawnproof carries its own copy because Fabric's exists only on Fabric, and only on recent versions. A test written
against Spawnproof's can run on NeoForge, Forge and older Minecraft once Spawnproof does
([the plan](https://github.com/GabePurc/spawnproof/issues/42)). The copy came by way of
[Horsing Around](https://github.com/GabePurc/horsing-around), whose tests run on it across every loader. Its files are
Apache-2.0, as Fabric API is, and say so at the top; the rest of Spawnproof is MIT.

A plain test implements `ClientGameTest` from the same package and is listed under `spawnproof` like any other. It gets
the game and no `TestContext`, and fails by throwing.

A screenshot check that saves a missing template image needs to know where the test mod's resources are:
`-Dspawnproof.gametest.testModResourcesPath=<the folder>`.

### Moving from 0.5.0

- Imports change from `net.fabricmc.fabric.api.client.gametest.v1` to `io.github.gabepurc.spawnproof.game`. Nothing else
  in a test does.
- The build turns Fabric's own client game tests off and adds a run ([setup](#setup)).
- A test written as Fabric's `FabricClientGameTest` isn't run any more: Fabric's tests need Fabric's context. Change it to
  Spawnproof's `ClientGameTest` (the same one method) and list it under `spawnproof`. A run says which classes it left
  out for this reason.

## Running

Spawnproof reads these system properties:

| Property | |
| --- | --- |
| `spawnproof.gametest` | Set (to anything) by the build's test run: what makes a game a test game. Without it Spawnproof does nothing |
| `spawnproof.tests` | Tests to run, by name, tag, class or mod id, comma separated; `*` matches anything. Unset: every test that runs by default |
| `spawnproof.skip` | Tests to leave out, the same way |
| `spawnproof.clock` | `frames` (default), `ticks` (the whole run [fast-forwarded](#fast-forwarding)) or `real` |
| `spawnproof.graphics` | `low` (default) or `normal`, for screenshots people will see |
| `spawnproof.output` | The results folder; `spawnproof/` in the game folder by default |

With Spawnproof's Gradle plugin (the [main README](../README.md#setup)), `-Pspawnproof.tests=hat` and the others on the
command line reach every test game: `./gradlew runClientGameTest -Pspawnproof.tests=hat`. Without it, pass them on in the
mod's build:

```groovy
tasks.named('runClientGameTest') {
	['spawnproof.tests', 'spawnproof.skip', 'spawnproof.clock', 'spawnproof.graphics'].each { name ->
		def value = providers.gradleProperty(name).orNull
		if (value != null) systemProperty name, value
	}
}
```

A name in `spawnproof.tests` that matches no test fails the run before anything starts. A typo would otherwise run
nothing and pass.

The game's exit code fails the Gradle task when any test fails. The console ends with a short summary: what failed, and
where the results are.

### Across several games

`spawnproof test`, in a mod's folder, runs its tests across several games at once, with one set of results
([the main README](../README.md#running-a-mods-tests-spawnproof-test) says how). Each game takes one test at a time from the
run, so the tests needn't know they share out: each still starts from the title screen with the default options. A test
that leaves a world open stops only its own game taking more; the others carry on with the rest.

### Results

`report.txt`:

```text
Spawnproof results: failed
2 tests: 1 passed, 1 failed. 23 checks, 1 failed. 6.1s, frame clock at 62 ticks a second.

## hat: FAILED (5.5s, 325 ticks, 1 of 16 checks failed)
== A supporter wearing the hat
  FAIL  hat drawn in the chosen colour: expected #8e2b2b, got none
  PASS  helmet not drawn
  screenshot front -> screenshots/hat/front.png
```

`results.json` holds the same, plus the game's versions and mods. Each test has its status (`passed`, `failed`, `error` or
`not-run`), duration, ticks, checks, screenshots, error and the warnings and errors logged while it ran. Its `format` and
`version` fields name the format, and `version` goes up when a field's meaning changes.

A test run's merged `results.json` is the same format with a few more fields: `games` (each game, the tests it ran, its
folder and exit code, and why it stopped if it stopped early), each test's `game`, `notes` (such as which tests a rerun
picked), and `selection.onlyFailures`.

## The frame clock

A test game spends most of its time waiting: a tick is 50 ms of the game's clock, however little of it the game needs. On
the frame clock, each drawn frame counts as the time a frame takes in a game at its default limit (5.9 a tick). So a test
game runs as fast as the machine can draw, and a tick gets the same frames on a busy machine as on an idle one. The
server keeps step with the client and stops waiting between ticks, as in `/tick sprint`.

The game reads its clock through `Util.getNanos()`. A mod's own code that times itself on `System.nanoTime()` would run at
real speed while the game around it runs faster. Use `GameClock.nanos()` there, or redirect the call in a test mixin.
`-Dspawnproof.clock=real` runs at normal speed, to tell a problem with the clock from a real one. A game that draws no
frame for 2 minutes writes down what its threads are doing and stops, failing the run. So does one that's still open a
minute after its tests ended, with the result it already has. Either way the threads are in `threads.txt` in the results
folder, kept with the run, as well as on the console.

### Fast-forwarding

Those 5.9 frames a tick are there so that what's drawn between ticks is what it would be in play, which a test of how a
camera moves needs. A stretch that only waits pays for them with nobody watching. A test can say so:

```java
t.section("Across the field");
t.fastForward(400);                          // 20 s of the game, a frame a tick
t.check("reached the far fence", ...);

try (FastForward quick = t.fastForward()) {  // or anything that waits
	game.waitFor(mc -> mc.player.getX() > 100);
}
```

While a test fast-forwards, each frame counts as a whole tick, so the game draws one frame a tick. Ticks are still ticks:
the client and the server keep step, the same number are counted, and the game's clock and the world's own time move on
as far as they would have. Only the frames between them go. In Spawnproof's own test, in a small world, the same 200
ticks went by 3.4 times as fast; how much a test gains depends on how much of a tick's cost is its frames.

What it isn't for: a stretch whose checks look between ticks. With a frame a tick, a camera that eases each frame, or
anything else a mod does by the frame, is doing what it would at 20 frames a second, not what it does in play. So the
default doesn't change, and a test that doesn't ask is drawn as before.

`-Dspawnproof.clock=ticks` fast-forwards a whole run: for a suite with nothing that looks between ticks, and to see what
a suite would gain and which of its tests notice. Each test's results say how many of its ticks were fast-forwarded
(`fastForwardedTicks`), and the run's last line adds them up, so a number that moved can be told from a clock that
changed. A fast-forward a test leaves open ends with the test. On real time there's nothing to fast-forward, and it
just waits.

## Building

`./gradlew :fabric:build` builds it. `./gradlew :fabric:runClientGameTest` runs Spawnproof's own tests of the runner in a
real game (`src/gametest`). `-Pspawnproof.tests=selftest-failing,plain` runs the ones that fail, throw and leave a
world open on purpose, to see how each is reported. `-Pspawnproof.tests=selftest-hanging` runs one that freezes the game
on purpose, to see a hung game noticed and stopped.
