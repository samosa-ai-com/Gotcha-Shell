package com.gotcha.shell.testclient

import android.os.ParcelFileDescriptor
import com.gotcha.shell.IShellService
import java.io.InputStream

/** Opens a pty session and measures keystroke echo latency. */
class SessionProbe(private val service: IShellService, private val log: (String) -> Unit) {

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
        const val KEYSTROKES = 20
        const val NANOS_PER_MS = 1_000_000L
        const val BUFFER = 4096
        const val PROMPT_TAIL = 80
    }
}
