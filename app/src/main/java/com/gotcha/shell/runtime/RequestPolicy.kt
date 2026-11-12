package com.gotcha.shell.runtime

/** Checks on values that arrive over Binder before they reach PRoot. */
object RequestPolicy {
    const val RUN_DEFAULT_TIMEOUT_S = 60
    const val RUN_MAX_TIMEOUT_S = 60 * 60
    const val JOB_MAX_TIMEOUT_S = 24 * 60 * 60

    private val envName = Regex("[A-Za-z_][A-Za-z0-9_]*")

    /**
     * Returns the entries unchanged, or throws [IllegalArgumentException].
     * PROOT_* would reconfigure PRoot itself and LD_* would change which
     * libraries PRoot (a host process) loads, so both are refused.
     */
    fun checkEnv(env: Array<String>?): List<String> = env.orEmpty().map { entry ->
        val name = entry.substringBefore('=', missingDelimiterValue = "")
        require(envName.matches(name)) { "Bad environment entry: $entry" }
        require(!name.startsWith("PROOT_") && !name.startsWith("LD_")) { "Environment variable not allowed: $name" }
        require('\u0000' !in entry) { "Environment entry contains NUL" }
        entry
    }

    /** An absolute guest path without NUL; PRoot resolves it inside the rootfs. */
    fun checkGuestPath(path: String?): String {
        require(!path.isNullOrEmpty() && path.startsWith("/")) { "Guest path must be absolute: $path" }
        require('\u0000' !in path) { "Guest path contains NUL" }
        return path
    }

    fun runTimeout(requested: Int): Int =
        if (requested <= 0) RUN_DEFAULT_TIMEOUT_S else requested.coerceAtMost(RUN_MAX_TIMEOUT_S)

    fun jobTimeout(requested: Int): Int =
        if (requested <= 0) JOB_MAX_TIMEOUT_S else requested.coerceAtMost(JOB_MAX_TIMEOUT_S)
}
