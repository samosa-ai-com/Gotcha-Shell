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
 * The lock is only held for bookkeeping, never while a session spawns or
 * closes, so [count], [resize] and [close] stay responsive while a terminal
 * opens. A slot is reserved (`pending`) before the spawn so concurrent opens
 * cannot exceed the cap.
 */
class SessionRegistry<S : ManagedSession>(val max: Int = MAX_SESSIONS) {
    private val sessions = LinkedHashMap<String, S>()
    private var pending = 0

    /** Sessions that are open; one still being spawned is not counted. */
    val count: Int get() = synchronized(sessions) { sessions.size }

    /**
     * Runs [create] if a slot is free and registers its session. [create]
     * gets the new id and the `onEnded` callback. Throws
     * [IllegalStateException] at the cap, or whatever [create] throws; in
     * both cases nothing is registered and no slot stays taken.
     */
    fun <R> open(create: (id: String, onEnded: () -> Unit) -> Pair<S, R>): Pair<String, R> {
        val id = UUID.randomUUID().toString()
        synchronized(sessions) {
            check(sessions.size + pending < max) { TOO_MANY }
            pending++
        }
        val ended = AtomicBoolean(false)
        var created: Pair<S, R>? = null
        try {
            created = create(id) {
                ended.set(true)
                release(id)
            }
        } finally {
            synchronized(sessions) {
                pending--
                // A session that already ended must not take a slot. If it
                // ends after this block, its release() removes the entry.
                if (created != null && !ended.get()) sessions[id] = created.first
            }
        }
        return id to checkNotNull(created).second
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
