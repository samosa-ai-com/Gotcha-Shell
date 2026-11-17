package com.gotcha.shell

import com.gotcha.shell.runtime.Scheduler
import com.gotcha.shell.runtime.WorkTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkTrackerTest {
    private class FakeScheduler : Scheduler {
        private var task: Runnable? = null
        var lastDelay = -1L

        override fun postDelayed(delayMs: Long, task: Runnable): () -> Unit {
            lastDelay = delayMs
            this.task = task
            return { if (this.task === task) this.task = null }
        }

        fun fire() = task?.also { task = null }?.run()
        val pending get() = task != null
    }

    private val scheduler = FakeScheduler()
    private var busy = 0
    private var idle = 0
    private val tracker = WorkTracker({ busy++ }, { idle++ }, scheduler, holdMs = 5000)

    @Test fun `first work goes to the foreground once`() {
        tracker.begin()
        tracker.begin()
        assertEquals(1, busy)
    }

    @Test fun `stays in the foreground for the hold time after the last work`() {
        tracker.begin()
        tracker.end()
        assertEquals(0, idle)
        assertEquals(5000, scheduler.lastDelay)
        scheduler.fire()
        assertEquals(1, idle)
    }

    @Test fun `work inside the hold time cancels the exit and does not flicker`() {
        tracker.begin()
        tracker.end()
        tracker.begin()
        assertEquals(false, scheduler.pending)
        tracker.end()
        scheduler.fire()
        assertEquals(1, busy)
        assertEquals(1, idle)
    }

    @Test fun `work still running keeps the foreground when the timer fires`() {
        tracker.begin()
        tracker.begin()
        tracker.end()
        scheduler.fire()
        assertEquals(0, idle)
        tracker.end()
        scheduler.fire()
        assertEquals(1, idle)
    }

    @Test fun `goes to the foreground again after leaving it`() {
        tracker.begin()
        tracker.end()
        scheduler.fire()
        tracker.begin()
        assertEquals(2, busy)
    }

    @Test fun `end without begin fails`() {
        assertThrows(IllegalStateException::class.java) { tracker.end() }
    }
}
