package com.gotcha.shell.runtime

/** JNI bindings to `shell_spawn.c`. */
object NativeSpawn {
    init {
        System.loadLibrary("shellspawn")
    }

    /**
     * Starts [argv] and returns `[pid, fd1, fd2, fd3]`, or null on failure.
     * [options] is `[stdinFd, rows, cols]`. rows > 0 gives the child a pty;
     * then fd1 is the pty master. Without a pty, fd2 is the child's stdout
     * and fd3 its stderr; fd1 writes its stdin, or is -1 when stdinFd >= 0
     * is used as stdin instead (the caller keeps that descriptor). The caller
     * owns every returned descriptor.
     */
    external fun spawn(argv: Array<String>, env: Array<String>, cwd: String, options: IntArray): IntArray?

    /** Exit code, 128+signal, [STILL_RUNNING] with [noHang], or below -128 on error. */
    external fun waitFor(pid: Int, noHang: Boolean): Int

    /** Signals the child's whole process group. */
    external fun kill(pid: Int, signal: Int): Int

    external fun setWindowSize(fd: Int, rows: Int, cols: Int): Int

    const val STILL_RUNNING = -2
}
