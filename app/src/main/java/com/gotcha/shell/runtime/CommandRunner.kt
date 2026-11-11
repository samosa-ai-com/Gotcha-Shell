package com.gotcha.shell.runtime

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.gotcha.shell.RunResult
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.concurrent.thread

/** Runs one command to completion with a timeout and an output cap. */
class CommandRunner(private val runtime: ShellRuntime) {

    fun run(cmd: String, timeoutSeconds: Int): RunResult {
        val proc = runtime.spawn(listOf("/bin/sh", "-c", cmd), pty = false)
        // No stdin for run-once commands: close it so readers see EOF.
        ParcelFileDescriptor.adoptFd(proc.fd1).close()
        val out = CappedReader(ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(proc.fd2)))
        val err = CappedReader(ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(proc.fd3)))

        val deadline = SystemClock.elapsedRealtime() + timeoutSeconds.coerceIn(1, MAX_TIMEOUT_S) * MS_PER_S
        var exit = NativeSpawn.waitFor(proc.pid, true)
        while (exit == NativeSpawn.STILL_RUNNING && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(POLL_MS)
            exit = NativeSpawn.waitFor(proc.pid, true)
        }
        val timedOut = exit == NativeSpawn.STILL_RUNNING
        if (timedOut) {
            NativeSpawn.kill(proc.pid, SIGKILL)
            exit = NativeSpawn.waitFor(proc.pid, false)
        }
        // A background child can hold the pipes open after the shell exits;
        // do not wait for it forever.
        out.join(DRAIN_MS)
        err.join(DRAIN_MS)
        return RunResult().apply {
            exitCode = exit
            stdout = out.text()
            stderr = err.text()
            this.timedOut = timedOut
            truncated = out.truncated || err.truncated
        }
    }

    /** Drains a stream on its own thread, keeping the first [OUTPUT_CAP] bytes. */
    private class CappedReader(stream: InputStream) {
        private val buffer = ByteArrayOutputStream()
        @Volatile var truncated = false
            private set
        private val worker = thread(name = "run-reader") {
            stream.use { input ->
                val chunk = ByteArray(CHUNK)
                while (true) {
                    val n = try { input.read(chunk) } catch (_: java.io.IOException) { -1 }
                    if (n < 0) break
                    synchronized(buffer) {
                        val room = OUTPUT_CAP - buffer.size()
                        if (n > room) truncated = true
                        if (room > 0) buffer.write(chunk, 0, minOf(n, room))
                    }
                }
            }
        }

        fun join(ms: Long) = worker.join(ms)

        fun text(): String = synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()) }
    }

    private companion object {
        const val OUTPUT_CAP = 32 * 1024
        const val CHUNK = 8192
        const val MAX_TIMEOUT_S = 3600
        const val MS_PER_S = 1000L
        const val POLL_MS = 50L
        const val DRAIN_MS = 2000L
        const val SIGKILL = 9
    }
}
