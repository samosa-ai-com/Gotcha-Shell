package com.gotcha.shell

import com.gotcha.shell.runtime.ManagedSession
import com.gotcha.shell.runtime.SessionRegistry
import com.gotcha.shell.runtime.WindowSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SessionRegistryTest {
    private class Fake(private val onEnded: () -> Unit) : ManagedSession {
        var ended = false
        var size: Pair<Int, Int>? = null

        override fun resize(rows: Int, cols: Int): Boolean {
            if (ended) return false
            size = rows to cols
            return true
        }

        override fun close() {
            if (ended) return
            ended = true
            onEnded()
        }
    }

    private val registry = SessionRegistry<Fake>(max = 2)

    private fun open() = registry.open { _, onEnded -> Fake(onEnded).let { it to it } }

    @Test fun `opens up to the cap and refuses the next`() {
        open()
        open()
        val e = assertThrows(IllegalStateException::class.java) { open() }
        assertTrue(e.message!!.startsWith("Too many sessions"))
        assertEquals(2, registry.count)
    }

    @Test fun `a refused open does not call the factory`() {
        open()
        open()
        var called = false
        assertThrows(IllegalStateException::class.java) {
            registry.open<Unit> { _, e -> called = true; Fake(e) to Unit }
        }
        assertFalse(called)
    }

    @Test fun `a failed factory takes no slot`() {
        assertThrows(IllegalStateException::class.java) { registry.open<Unit> { _, _ -> error("spawn failed") } }
        assertEquals(0, registry.count)
    }

    @Test fun `closeSession frees the slot`() {
        val (id, fake) = open()
        assertTrue(registry.close(id))
        assertTrue(fake.ended)
        assertEquals(0, registry.count)
        open()
        open()
    }

    @Test fun `a session that ends on its own frees the slot`() {
        val (_, fake) = open()
        open()
        fake.close()
        assertEquals(1, registry.count)
        open()
    }

    @Test fun `a session that ends while it is being created is not kept`() {
        registry.open { _, onEnded -> Fake(onEnded).also { it.close() }.let { it to it } }
        assertEquals(0, registry.count)
    }

    @Test fun `unknown ids return false`() {
        assertFalse(registry.resize("nope", 24, 80))
        assertFalse(registry.close("nope"))
    }

    @Test fun `an id is not accepted after the session ended`() {
        val (id, fake) = open()
        fake.close()
        assertFalse(registry.resize(id, 10, 10))
        assertFalse(registry.close(id))
        registry.close(id)
        val (id2, _) = open()
        assertNotEquals(id, id2)
        assertFalse(registry.resize(id, 10, 10))
    }

    @Test fun `resize reaches the session`() {
        val (id, fake) = open()
        assertTrue(registry.resize(id, 40, 120))
        assertEquals(40 to 120, fake.size)
    }

    @Test fun `closeAll ends every session`() {
        val (_, a) = open()
        val (_, b) = open()
        registry.closeAll()
        assertTrue(a.ended && b.ended)
        assertEquals(0, registry.count)
    }

    @Test fun `ids are random UUIDs`() {
        val (a, _) = open()
        val (b, _) = open()
        assertNotEquals(a, b)
        java.util.UUID.fromString(a)
    }

    @Test fun `concurrent opens never exceed the cap`() {
        val big = SessionRegistry<Fake>(max = 4)
        val threads = 32
        val start = CountDownLatch(1)
        val opened = AtomicInteger()
        val refused = AtomicInteger()
        val pool = Executors.newFixedThreadPool(threads)
        repeat(threads) {
            pool.execute {
                start.await()
                try {
                    big.open { _, onEnded ->
                        Thread.sleep(20)
                        Fake(onEnded).let { it to it }
                    }
                    opened.incrementAndGet()
                } catch (_: IllegalStateException) {
                    refused.incrementAndGet()
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(4, opened.get())
        assertEquals(threads - 4, refused.get())
        assertEquals(4, big.count)
    }

    @Test fun `a slow spawn does not block count, resize or close`() {
        val (id, fake) = open()
        val inFactory = CountDownLatch(1)
        val release = CountDownLatch(1)
        val opener = Thread {
            registry.open { _, onEnded ->
                inFactory.countDown()
                release.await()
                Fake(onEnded).let { it to it }
            }
        }
        opener.start()
        assertTrue(inFactory.await(5, TimeUnit.SECONDS))
        val done = CountDownLatch(1)
        Thread {
            assertEquals(1, registry.count)
            assertTrue(registry.resize(id, 5, 5))
            assertEquals(5 to 5, fake.size)
            assertTrue(registry.close(id))
            done.countDown()
        }.start()
        assertTrue("registry blocked during a spawn", done.await(2, TimeUnit.SECONDS))
        release.countDown()
        opener.join(5000)
        assertEquals(1, registry.count)
    }

    @Test fun `a slot reserved by a slow spawn counts against the cap`() {
        open()
        val inFactory = CountDownLatch(1)
        val release = CountDownLatch(1)
        val opener = Thread {
            registry.open { _, onEnded ->
                inFactory.countDown()
                release.await()
                Fake(onEnded).let { it to it }
            }
        }
        opener.start()
        assertTrue(inFactory.await(5, TimeUnit.SECONDS))
        assertThrows(IllegalStateException::class.java) { open() }
        release.countDown()
        opener.join(5000)
        assertEquals(2, registry.count)
    }

    @Test fun `window sizes are clamped`() {
        assertEquals(1, WindowSize.clamp(0))
        assertEquals(1, WindowSize.clamp(-5))
        assertEquals(80, WindowSize.clamp(80))
        assertEquals(WindowSize.MAX, WindowSize.clamp(70000))
    }
}
