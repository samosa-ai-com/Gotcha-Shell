package com.gotcha.shell.runtime

/**
 * Pty dimensions from a client. TIOCSWINSZ takes unsigned 16-bit values, so
 * 0 or a negative number would reach the kernel as a huge or empty size.
 */
object WindowSize {
    const val MAX = 1000

    fun clamp(value: Int): Int = value.coerceIn(1, MAX)
}
