package com.gotcha.shell

import com.gotcha.shell.runtime.PushedRuntimeSource
import com.gotcha.shell.runtime.RuntimeBundle
import com.gotcha.shell.runtime.RuntimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A bundle Gotcha pushed takes precedence over the backend call, and a
 * malformed one is refused at the moment it is offered rather than later.
 */
class PushedRuntimeSourceTest {

    private class Fixed(private val url: String) : RuntimeSource {
        override fun resolve(): RuntimeBundle = RuntimeBundle("fallback", url, SHA)
    }

    private val fallbackUrl = "https://fallback.example/x.tar.gz"

    @Test
    fun usesTheFallbackUntilSomethingIsPushed() {
        val source = PushedRuntimeSource(Fixed(fallbackUrl))
        assertFalse(source.hasPushed)
        assertEquals(fallbackUrl, source.resolve().url)
    }

    @Test
    fun aPushedBundleWins() {
        val source = PushedRuntimeSource(Fixed(fallbackUrl))
        source.offer("5.1.107.91-1", PUSHED, SHA)
        assertTrue(source.hasPushed)
        assertEquals(PUSHED, source.resolve().url)
        assertEquals("5.1.107.91-1", source.resolve().version)
    }

    @Test
    fun theMostRecentPushedBundleWins() {
        val source = PushedRuntimeSource(Fixed(fallbackUrl))
        source.offer("1", PUSHED, SHA)
        source.offer("2", "https://other.example/y.tar.gz", SHA)
        assertEquals("2", source.resolve().version)
    }

    @Test(expected = IllegalStateException::class)
    fun refusesAPlainHttpUrl() {
        PushedRuntimeSource(Fixed(fallbackUrl)).offer("1", "http://example.com/x.tar.gz", SHA)
    }

    @Test(expected = IllegalStateException::class)
    fun refusesABadChecksum() {
        PushedRuntimeSource(Fixed(fallbackUrl)).offer("1", PUSHED, "not-a-checksum")
    }

    @Test(expected = IllegalStateException::class)
    fun refusesAnEmptyVersion() {
        PushedRuntimeSource(Fixed(fallbackUrl)).offer("", PUSHED, SHA)
    }

    @Test
    fun aPushedBundleExpires() {
        var now = 1_000L
        val source = PushedRuntimeSource(Fixed(fallbackUrl), ttlMs = 10_000L, clock = { now })
        source.offer("1", PUSHED, SHA)
        assertTrue(source.hasPushed)
        now += 10_001L
        assertFalse(source.hasPushed)
        assertEquals(fallbackUrl, source.resolve().url)
    }

    @Test
    fun clearFallsBackImmediately() {
        val source = PushedRuntimeSource(Fixed(fallbackUrl))
        source.offer("1", PUSHED, SHA)
        source.clear()
        assertFalse(source.hasPushed)
        assertEquals(fallbackUrl, source.resolve().url)
    }

    private companion object {
        const val PUSHED = "https://signed.example/b.tar.gz?sig=abc"
        const val SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    }
}
