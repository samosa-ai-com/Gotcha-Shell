package com.gotcha.shell.runtime

import android.os.ParcelFileDescriptor
import com.gotcha.shell.RunResult
import kotlin.concurrent.thread

/**
 * Moves files across the app boundary as descriptors only. Both directions
 * run `cat` inside PRoot, so guest paths, including symlinks, resolve the
 * way the guest sees them and never as host paths.
 */
class FileTransfer(private val runtime: ShellRuntime, private val runner: CommandRunner) {

    fun import(source: ParcelFileDescriptor, guestPath: String): RunResult = source.use {
        val path = RequestPolicy.checkGuestPath(guestPath)
        runner.execute(
            // The path is passed as $1, never spliced into the script.
            listOf("/bin/sh", "-c", "mkdir -p -- \"$(dirname -- \"$1\")\" && cat > \"$1\"", "sh", path),
            ShellRuntime.Options(stdinFd = source.fd),
            TRANSFER_TIMEOUT_S,
        )
    }

    /** A pipe carrying the file's bytes, or null if it is not a readable regular file. */
    fun export(guestPath: String): ParcelFileDescriptor? {
        val path = RequestPolicy.checkGuestPath(guestPath)
        val check = runner.execute(
            listOf("/bin/sh", "-c", "test -f \"$1\" && test -r \"$1\"", "sh", path),
            ShellRuntime.Options(),
            CHECK_TIMEOUT_S,
        )
        if (check.exitCode != 0) return null
        val proc = runtime.spawn(listOf("/bin/cat", "--", path))
        if (proc.fd1 >= 0) ParcelFileDescriptor.adoptFd(proc.fd1).close()
        // Discard stderr and reap the child once the reader is done.
        thread(name = "export-reap") {
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(proc.fd3)).use { it.readBytes() }
            NativeSpawn.waitFor(proc.pid, false)
        }
        return ParcelFileDescriptor.adoptFd(proc.fd2)
    }

    private companion object {
        const val TRANSFER_TIMEOUT_S = 60 * 60
        const val CHECK_TIMEOUT_S = 30
    }
}
