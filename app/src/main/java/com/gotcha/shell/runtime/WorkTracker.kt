package com.gotcha.shell.runtime

/** Runs a task later; the returned function cancels it. */
fun interface Scheduler {
    fun postDelayed(delayMs: Long, task: Runnable): () -> Unit
}

/**
 * Counts work in progress. The service keeps itself started and in the
 * foreground while the count is above zero: the spike showed Android kills a
 * busy PRoot within minutes otherwise, together with the whole app.
 *
 * The service stays in the foreground for [holdMs] after the last piece of
 * work ends, so a run of short commands does not make the notification
 * appear and vanish each time. New work within that time cancels the exit.
 */
class WorkTracker(
    private val onBusy: () -> Unit,
    private val onIdle: () -> Unit,
    private val scheduler: Scheduler,
    private val holdMs: Long = HOLD_MS,
) {
    private var count = 0
    private var foreground = false
    private var cancelIdle: (() -> Unit)? = null

    @Synchronized
    fun begin() {
        count++
        cancelIdle?.invoke()
        cancelIdle = null
        if (!foreground) {
            foreground = true
            onBusy()
        }
    }

    @Synchronized
    fun end() {
        check(count > 0) { "end() without begin()" }
        if (--count == 0) cancelIdle = scheduler.postDelayed(holdMs, ::leaveIfIdle)
    }

    @Synchronized
    private fun leaveIfIdle() {
        cancelIdle = null
        if (count == 0 && foreground) {
            foreground = false
            onIdle()
        }
    }

    inline fun <T> around(block: () -> T): T {
        begin()
        try {
            return block()
        } finally {
            end()
        }
    }

    companion object {
        const val HOLD_MS = 5_000L
    }
}
