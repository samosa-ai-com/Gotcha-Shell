package com.gotcha.shell

import com.gotcha.shell.runtime.SessionEnd
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionEndTest {
    private val signals = mutableListOf<Int>()
    private var slept = 0L

    private fun end(exited: () -> Boolean) =
        SessionEnd.end(signal = { signals += it }, exited = exited, sleep = { slept += it })

    @Test fun `asks PRoot to quit and stops when it exits`() {
        var polls = 0
        end { signals.isNotEmpty() && ++polls > 3 }
        assertEquals(listOf(SessionEnd.SIGQUIT), signals)
    }

    @Test fun `kills PRoot that is still running after the grace period`() {
        end { false }
        assertEquals(listOf(SessionEnd.SIGQUIT, SessionEnd.SIGKILL), signals)
        assertEquals(SessionEnd.GRACE_MS, slept)
    }

    @Test fun `never signals a process that has already been reaped`() {
        end { true }
        assertEquals(emptyList<Int>(), signals)
    }
}
