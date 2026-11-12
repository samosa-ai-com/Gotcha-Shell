package com.gotcha.shell.runtime

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.gotcha.shell.RunRequest
import com.gotcha.shell.RunResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

/** Runs one command to completion with a timeout and an output cap. */
class CommandRunner(private val runtime: ShellRuntime) {

    fun run(request: RunRequest): RunResult = request.stdin.use { stdin ->
        execute(
            listOf("/bin/sh", "-c", request.cmd),
            ShellRuntime.Options(
                cwd = request.cwd?.let(RequestPolicy::checkGuestPath),
                env = RequestPolicy.checkEnv(request.env),
                stdinFd = stdin?.fd ?: -1,
            ),
            RequestPolicy.runTimeout(request.timeoutSeconds),
        )
    }

    /** Runs [argv] in the guest and waits up to [timeoutSeconds]. */
    fun execute(argv: List<String>, options: ShellRuntime.Options, timeoutSeconds: Int): RunResult {
        val proc = runtime.spawn(argv, options)
        // Without a caller stdin: close ours so the command sees EOF.
        if (proc.fd1 >= 0) ParcelFileDescriptor.adoptFd(proc.fd1).close()
        val out = CappedReader(ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(proc.fd2)))
        val err = CappedReader(ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(proc.fd3)))

        val deadline = SystemClock.elapsedRealtime() + timeoutSeconds * MS_PER_S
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
                var n = readOrEof(input, chunk)
                while (n >= 0) {
                    synchronized(buffer) {
                        val room = OUTPUT_CAP - buffer.size()
                        if (n > room) truncated = true
                        if (room > 0) buffer.write(chunk, 0, minOf(n, room))
                    }
                    n = readOrEof(input, chunk)
                }
            }
        }

        fun join(ms: Long) = worker.join(ms)

        fun text(): String = synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()) }

        private fun readOrEof(input: InputStream, chunk: ByteArray): Int = try {
            input.read(chunk)
        } catch (_: IOException) {
            -1
        }
    }

    private companion object {
        const val OUTPUT_CAP = 32 * 1024
        const val CHUNK = 8192
        const val MS_PER_S = 1000L
        const val POLL_MS = 50L
        const val DRAIN_MS = 2000L
        const val SIGKILL = 9
    }
}
