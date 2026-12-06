package io.github.gabepurc.spawnproof.test;

/**
 * A stretch of a test with nobody watching, from {@link TestContext#fastForward()} until it's closed: the game draws one
 * frame a tick, where it otherwise draws about six.
 */
public interface FastForward extends AutoCloseable {
	/** Back to every frame. Closing it twice does nothing more. */
	@Override
	void close();
}
