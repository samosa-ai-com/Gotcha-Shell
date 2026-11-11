package com.gotcha.shell.runtime

/** JNI bindings to `shell_spawn.c`. */
object NativeSpawn {
    init {
        System.loadLibrary("shellspawn")
    }

    /**
     * Starts [argv] and returns `[pid, fd1, fd2, fd3]`, or null on failure.
     * [rows] > 0 gives the child a pty of [rows] x [cols]; then fd1 is the
     * pty master. Without, fd1 is the child's stdin,
     * fd2 its stdout and fd3 its stderr. The caller owns the descriptors.
     */
    external fun spawn(
        argv: Array<String>,
        env: Array<String>,
        cwd: String,
        rows: Int,
        cols: Int,
    ): IntArray?

    /** Exit code, 128+signal, [STILL_RUNNING] with [noHang], or below -128 on error. */
    external fun waitFor(pid: Int, noHang: Boolean): Int

    /** Signals the child's whole process group. */
    external fun kill(pid: Int, signal: Int): Int

    external fun setWindowSize(fd: Int, rows: Int, cols: Int): Int

    const val STILL_RUNNING = -2
}
