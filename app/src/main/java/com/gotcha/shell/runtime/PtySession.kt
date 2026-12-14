package com.gotcha.shell.runtime

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * An interactive shell on a pty that stays inside this app. The client gets
 * one end of a socket pair and we copy bytes between it and the pty master;
 * passing the pty itself to another app may be refused by SELinux.
 */
class PtySession private constructor(
    private val pid: Int,
    private val master: ParcelFileDescriptor,
    private val local: ParcelFileDescriptor,
    private val onClose: () -> Unit,
) : ManagedSession {
    @Volatile private var closed = false

    /** True once the wait thread has reaped [pid]; it must not be signalled after that. */
    @Volatile private var exited = false

    @Synchronized
    override fun resize(rows: Int, cols: Int): Boolean {
        if (closed) return false
        return NativeSpawn.setWindowSize(master.fd, WindowSize.clamp(rows), WindowSize.clamp(cols)) == 0
    }

    private fun start() {
        val ptyIn = ParcelFileDescriptor.AutoCloseInputStream(master.dup())
        val ptyOut = ParcelFileDescriptor.AutoCloseOutputStream(master.dup())
        val sockIn = ParcelFileDescriptor.AutoCloseInputStream(local.dup())
        val sockOut = ParcelFileDescriptor.AutoCloseOutputStream(local.dup())
        thread(name = "pty-out-$pid") { pump(ptyIn, sockOut) }
        thread(name = "pty-in-$pid") { pump(sockIn, ptyOut) }
        thread(name = "pty-wait-$pid") {
            NativeSpawn.waitFor(pid, false)
            exited = true
            close()
        }
    }

    private fun pump(from: InputStream, to: OutputStream) {
        val buf = ByteArray(BUFFER)
        try {
            var n = from.read(buf)
            while (n >= 0) {
                to.write(buf, 0, n)
                to.flush()
                n = from.read(buf)
            }
        } catch (_: IOException) {
            // Either side went away; fall through to close.
        } finally {
            runCatching { from.close() }
            runCatching { to.close() }
        }
        close()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        // PRoot ignores SIGHUP, so ending the session must end PRoot itself,
        // or the login shell keeps running (issue #5). Off this thread: the
        // grace period must not hold the lock or a pump thread.
        if (!exited) {
            thread(name = "pty-end-$pid", isDaemon = true) {
                SessionEnd.end(signal = { NativeSpawn.kill(pid, it) }, exited = { exited })
            }
        }
        // The pump threads hold dups of the socket; shutdown() (unlike close)
        // wakes their blocked reads and tells the client the session ended.
        runCatching { Os.shutdown(local.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { local.close() }
        runCatching { master.close() }
        onClose()
    }

    companion object {
        private const val BUFFER = 8192

        /** A started session and the client's end of its socket. */
        class Opened(val session: PtySession, val socket: ParcelFileDescriptor)

        /**
         * Starts a login shell. [onClose] runs once when the session ends
         * from either side; it does not run if this throws.
         */
        fun open(runtime: ShellRuntime, rows: Int, cols: Int, onClose: () -> Unit): Opened {
            val proc = runtime.spawn(
                listOf("/bin/bash", "-l"),
                ShellRuntime.Options(rows = WindowSize.clamp(rows), cols = WindowSize.clamp(cols)),
            )
            val pair = ParcelFileDescriptor.createSocketPair()
            val session = PtySession(proc.pid, ParcelFileDescriptor.adoptFd(proc.fd1), pair[0], onClose)
            session.start()
            return Opened(session, pair[1])
        }
    }
}
