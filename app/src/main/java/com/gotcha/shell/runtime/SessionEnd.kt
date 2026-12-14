package com.gotcha.shell.runtime

/**
 * How a terminal session's PRoot is ended when the client closes it.
 *
 * PRoot ignores SIGHUP and every other terminating signal except the
 * abnormal ones, so a hangup alone leaves it and the login shell running.
 * On SIGQUIT it kills every process it traces and then exits, which ends
 * the shell and anything started from it. An interactive bash puts itself
 * and its jobs in their own process groups, so signalling PRoot's group
 * does not reach them; PRoot's own SIGQUIT handling does.
 *
 * If PRoot is still there after [GRACE_MS], it gets SIGKILL. That is the
 * last resort only: a killed tracer releases its tracees instead of killing
 * them, so the SIGQUIT comes first.
 */
internal object SessionEnd {
    const val SIGQUIT = 3
    const val SIGKILL = 9
    const val GRACE_MS = 2000L
    private const val POLL_MS = 50L

    /**
     * Sends [signal] SIGQUIT, waits up to [GRACE_MS] for [exited] to turn
     * true, then sends SIGKILL if it has not. Never signals once [exited] is
     * true, so a reaped pid that the system reuses is left alone. Blocks;
     * call it off any thread that must stay responsive.
     */
    fun end(
        signal: (Int) -> Unit,
        exited: () -> Boolean,
        sleep: (Long) -> Unit = Thread::sleep,
    ) {
        if (exited()) return
        signal(SIGQUIT)
        var waited = 0L
        while (waited < GRACE_MS) {
            if (exited()) return
            sleep(POLL_MS)
            waited += POLL_MS
        }
        if (!exited()) signal(SIGKILL)
    }
}
