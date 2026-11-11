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
) {
    @Volatile private var closed = false

    private fun start() {
        val ptyIn = ParcelFileDescriptor.AutoCloseInputStream(master.dup())
        val ptyOut = ParcelFileDescriptor.AutoCloseOutputStream(master.dup())
        val sockIn = ParcelFileDescriptor.AutoCloseInputStream(local.dup())
        val sockOut = ParcelFileDescriptor.AutoCloseOutputStream(local.dup())
        thread(name = "pty-out-$pid") { pump(ptyIn, sockOut) }
        thread(name = "pty-in-$pid") { pump(sockIn, ptyOut) }
        thread(name = "pty-wait-$pid") {
            NativeSpawn.waitFor(pid, false)
            close()
        }
    }

    private fun pump(from: InputStream, to: OutputStream) {
        val buf = ByteArray(BUFFER)
        try {
            from.use { input ->
                to.use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        output.flush()
                    }
                }
            }
        } catch (_: IOException) {
            // Either side went away; fall through to close.
        }
        close()
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        NativeSpawn.kill(pid, SIGHUP)
        // The pump threads hold dups of the socket; shutdown() (unlike close)
        // wakes their blocked reads and tells the client the session ended.
        runCatching { Os.shutdown(local.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { local.close() }
        runCatching { master.close() }
    }

    companion object {
        private const val BUFFER = 8192
        private const val SIGHUP = 1

        /** Starts a login shell and returns the client's end of the socket. */
        fun open(runtime: ShellRuntime, rows: Int, cols: Int): ParcelFileDescriptor {
            val proc = runtime.spawn(listOf("/bin/bash", "-l"), pty = true, rows = rows, cols = cols)
            val pair = ParcelFileDescriptor.createSocketPair()
            PtySession(proc.pid, ParcelFileDescriptor.adoptFd(proc.fd1), pair[0]).start()
            return pair[1]
        }
    }
}
