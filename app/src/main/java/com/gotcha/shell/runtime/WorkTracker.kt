package com.gotcha.shell.runtime

/**
 * Counts work in progress. The service keeps itself started and in the
 * foreground while the count is above zero: the spike showed Android kills a
 * busy PRoot within minutes otherwise, together with the whole app.
 */
class WorkTracker(private val onBusy: () -> Unit, private val onIdle: () -> Unit) {
    private var count = 0

    @Synchronized
    fun begin() {
        if (count++ == 0) onBusy()
    }

    @Synchronized
    fun end() {
        check(count > 0) { "end() without begin()" }
        if (--count == 0) onIdle()
    }

    inline fun <T> around(block: () -> T): T {
        begin()
        try {
            return block()
        } finally {
            end()
        }
    }
}
