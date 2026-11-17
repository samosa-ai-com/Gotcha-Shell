package com.gotcha.shell.testclient

import android.os.ParcelFileDescriptor
import com.gotcha.shell.IShellService
import java.io.InputStream

/** Opens a pty session and measures keystroke echo latency. */
class SessionProbe(private val service: IShellService, private val log: (String) -> Unit) {

    /** Runs the session action named [action] (a session_* name or "resize"). */
    fun perform(action: String, intent: android.content.Intent) {
        when (action) {
            "session" -> run()
            "resize" -> resize(intent.getStringExtra("tui"))
            "session_reinstall" -> reinstall()
            "session_reset" -> resetWithSession()
            "session_hold" -> hold(intent.getLongExtra("hold_ms", HOLD_MS))
            else -> cap()
        }
    }

    /** Opens a pty session and times single keystrokes until bash echoes them. */
    fun run() {
        val pfd = service.openSession(ROWS, COLS)
        val input = ParcelFileDescriptor.AutoCloseInputStream(pfd.dup())
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        // Wait for a prompt, then type.
        log("prompt: " + readUntil(input) { it.contains("# ") || it.contains("$ ") }.takeLast(PROMPT_TAIL))
        val samples = (1..KEYSTROKES).map {
            val t0 = System.nanoTime()
            out.write('x'.code)
            out.flush()
            readUntil(input) { it.contains('x') }
            (System.nanoTime() - t0) / NANOS_PER_MS
        }.sorted()
        log("echo latency ms: min=${samples.first()} median=${samples[samples.size / 2]} max=${samples.last()}")
        out.write("\u0015echo session-ok; exit\n".toByteArray())
        out.flush()
        log("tail: " + readUntil(input) { it.contains("session-ok\r\n") }.takeLast(PROMPT_TAIL))
        out.close()
        input.close()
    }

    /**
     * Opens a session by handle, prints `stty size`, resizes, prints it again,
     * and optionally runs a full-screen program ([tui], for example "vim" or
     * "htop") and logs the start of what it drew.
     */
    fun resize(tui: String?) {
        val handle = service.openSessionHandle(ROWS, COLS)
        log("session id: ${handle.sessionId}")
        val input = ParcelFileDescriptor.AutoCloseInputStream(handle.socket.dup())
        val out = ParcelFileDescriptor.AutoCloseOutputStream(handle.socket)
        readUntil(input) { it.contains("# ") || it.contains("$ ") }
        log("size before: ${sttySize(input, out)}")
        log("resizeSession -> ${service.resizeSession(handle.sessionId, RESIZED_ROWS, RESIZED_COLS)}")
        log("size after: ${sttySize(input, out)}")
        if (tui != null) {
            out.write("$tui\n".toByteArray())
            out.flush()
            Thread.sleep(TUI_MS)
            val drawn = StringBuilder()
            while (input.available() > 0) {
                val buf = ByteArray(input.available())
                drawn.append(String(buf, 0, input.read(buf)))
            }
            log("$tui drew ${drawn.length} bytes, alternate screen: ${drawn.contains("\u001b[?1049h")}")
            // Quit vim with :q!, anything else (htop, top) with q, and check
            // that the program left the alternate screen, which means it
            // accepted the key and the shell is back.
            out.write((if (tui == "vim") "\u001b:q!\n" else "q").toByteArray())
            out.flush()
            val tail = readUntil(input) { it.contains("\u001b[?1049l") }
            log("$tui accepted the quit key: ${tail.contains("\u001b[?1049l")}")
        }
        log("closeSession -> ${service.closeSession(handle.sessionId)}")
        log("closeSession again -> ${service.closeSession(handle.sessionId)}")
        log("resizeSession after close -> ${service.resizeSession(handle.sessionId, ROWS, COLS)}")
        input.close()
        out.close()
    }

    /** Opens a session, runs install, and checks that the session was hung up. */
    fun reinstall() = endsWith("install") { service.install(null) }

    /** Opens a session, runs reset, and checks that the session was hung up. */
    fun resetWithSession() = endsWith("reset") { service.reset() }

    private fun endsWith(what: String, call: () -> Unit) {
        val handle = service.openSessionHandle(ROWS, COLS)
        val input = ParcelFileDescriptor.AutoCloseInputStream(handle.socket)
        log("opened ${handle.sessionId}, sessions=${service.info.sessionCount}")
        call()
        log("$what returned, sessions=${service.info.sessionCount}")
        // A hung-up session reads to end of stream once the prompt is drained.
        val buf = ByteArray(BUFFER)
        var n = input.read(buf)
        while (n >= 0) n = input.read(buf)
        log("socket closed after $what: true")
        log("closeSession on the ended session -> ${service.closeSession(handle.sessionId)}")
        input.close()
    }

    /** Opens a session and keeps it open for [ms], so the test can kill this process meanwhile. */
    fun hold(ms: Long) {
        val handle = service.openSessionHandle(ROWS, COLS)
        log("holding ${handle.sessionId}, sessions=${service.info.sessionCount}")
        Thread.sleep(ms)
        service.closeSession(handle.sessionId)
    }

    /** Opens sessions until the cap refuses one, then frees a slot and opens again. */
    fun cap() {
        val handles = ArrayList<com.gotcha.shell.SessionHandle>()
        try {
            while (true) handles += service.openSessionHandle(ROWS, COLS)
        } catch (e: IllegalStateException) {
            log("refused after ${handles.size}: ${e.message}")
        }
        log("info: ${service.info.sessionCount}/${service.info.maxSessions}")
        log("closeSession -> ${service.closeSession(handles[0].sessionId)}")
        log("info after close: ${service.info.sessionCount}")
        handles += service.openSessionHandle(ROWS, COLS)
        log("reopened, info: ${service.info.sessionCount}")
        handles.forEach { service.closeSession(it.sessionId) }
        log("info after closing all: ${service.info.sessionCount}")
    }

    private fun sttySize(input: InputStream, out: java.io.OutputStream): String {
        out.write("\u0015stty size\n".toByteArray())
        out.flush()
        val text = readUntil(input) { Regex("\\d+ \\d+\r\n").containsMatchIn(it) }
        return Regex("(\\d+ \\d+)\r\n").find(text)?.groupValues?.get(1) ?: "?"
    }

    private fun readUntil(input: InputStream, done: (String) -> Boolean): String {
        val seen = StringBuilder()
        val buf = ByteArray(BUFFER)
        while (!done(seen.toString())) {
            val n = input.read(buf)
            if (n < 0) break
            seen.append(String(buf, 0, n))
        }
        return seen.toString()
    }

    private companion object {
        const val ROWS = 24
        const val COLS = 80
        const val RESIZED_ROWS = 40
        const val RESIZED_COLS = 132
        const val TUI_MS = 1500L
        const val HOLD_MS = 60_000L
        const val KEYSTROKES = 20
        const val NANOS_PER_MS = 1_000_000L
        const val BUFFER = 4096
        const val PROMPT_TAIL = 80
    }
}
