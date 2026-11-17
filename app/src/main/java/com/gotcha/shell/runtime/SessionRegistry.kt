package com.gotcha.shell.runtime

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** What the registry needs from a session; [PtySession] implements it. */
interface ManagedSession {
    /** False when the session has already ended. */
    fun resize(rows: Int, cols: Int): Boolean

    /** Ends the session; safe to call more than once. */
    fun close()
}

/**
 * Open pty sessions by id, capped at [max]. The id is a random UUID, so a
 * caller cannot guess another session's. A session leaves the registry when
 * it ends from either side: the creator passes `onEnded` to the session, and
 * it must be called once when the session ends.
 *
 * Lock order: this lock is never held while calling into a session, except
 * inside [open] where the factory runs under it so the cap cannot be
 * exceeded by concurrent opens. A session's own lock is taken by its end
 * path before `onEnded` takes ours, and the factory does not take it, so
 * the two cannot deadlock.
 */
class SessionRegistry<S : ManagedSession>(val max: Int = MAX_SESSIONS) {
    private val sessions = LinkedHashMap<String, S>()

    val count: Int get() = synchronized(sessions) { sessions.size }

    /**
     * Runs [create] if a slot is free and registers its session. [create]
     * gets the new id and the `onEnded` callback. Throws
     * [IllegalStateException] at the cap, or whatever [create] throws; in
     * both cases nothing is registered.
     */
    fun <R> open(create: (id: String, onEnded: () -> Unit) -> Pair<S, R>): Pair<String, R> =
        synchronized(sessions) {
            check(sessions.size < max) { TOO_MANY }
            val id = UUID.randomUUID().toString()
            val ended = AtomicBoolean(false)
            val (session, extra) = create(id) {
                ended.set(true)
                release(id)
            }
            // A session that already ended must not take a slot. If its end
            // path runs on another thread it is blocked in release() until
            // we leave this block, and removes the entry right after.
            if (!ended.get()) sessions[id] = session
            id to extra
        }

    fun resize(id: String, rows: Int, cols: Int): Boolean {
        val session = synchronized(sessions) { sessions[id] } ?: return false
        return session.resize(rows, cols)
    }

    fun close(id: String): Boolean {
        val session = synchronized(sessions) { sessions.remove(id) } ?: return false
        session.close()
        return true
    }

    fun closeAll() {
        val all = synchronized(sessions) { sessions.values.toList().also { sessions.clear() } }
        all.forEach { it.close() }
    }

    private fun release(id: String) {
        synchronized(sessions) { sessions.remove(id) }
    }

    companion object {
        const val MAX_SESSIONS = 4
        const val TOO_MANY = "Too many sessions (limit $MAX_SESSIONS)"
    }
}
