package com.gotcha.shell.runtime

import java.io.File
import java.nio.file.Files

/** Files the companion owns inside the rootfs. Rewritten on install and repair. */
object RootfsConfig {

    fun apply(root: File, dnsServers: List<String> = emptyList()) {
        writeFresh(File(root, "etc/resolv.conf"), resolvConf(dnsServers))
        // apt drops to the _apt user for downloads; under PRoot's fake root
        // that user cannot write the partial directory.
        writeFresh(File(root, "etc/apt/apt.conf.d/99gotcha-shell"), "APT::Sandbox::User \"root\";\n")
        writeFresh(File(root, "etc/hostname"), "gotcha-shell\n")
        val hosts = File(root, "etc/hosts")
        if (!hosts.isFile || "gotcha-shell" !in hosts.readText()) {
            hosts.appendText("127.0.0.1 localhost\n::1 localhost\n127.0.1.1 gotcha-shell\n")
        }
        val group = File(root, "etc/group")
        if (group.isFile) {
            val missing = missingGroupLines(group.readText(), androidGroups())
            if (missing.isNotEmpty()) group.appendText(missing)
        }
        File(root, "root").mkdirs()
        File(root, "tmp").apply { mkdirs() }.setWritable(true, false)
    }

    /** Used when the active network reports no DNS servers. */
    private val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")

    /** glibc reads at most three nameserver lines (MAXNS). */
    private const val MAX_NAMESERVERS = 3

    /** resolv.conf text for [servers], or for public resolvers when empty. */
    fun resolvConf(servers: List<String>): String =
        servers.distinct().ifEmpty { FALLBACK_DNS }.take(MAX_NAMESERVERS)
            .joinToString("") { "nameserver $it\n" }

    /**
     * Rewrites resolv.conf when [servers] give different text, so the guest
     * follows the phone between Wi-Fi and mobile data. Returns true if written.
     */
    @Synchronized
    fun refreshDns(root: File, servers: List<String>): Boolean {
        val file = File(root, "etc/resolv.conf")
        val text = resolvConf(servers)
        if (!Files.isSymbolicLink(file.toPath()) && file.isFile && file.readText() == text) return false
        writeFresh(file, text)
        return true
    }

    /** Replaces [file], which may be a symlink in the base image (resolv.conf is). */
    private fun writeFresh(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.delete()
        file.writeText(text)
    }

    /** Supplementary group ids of this process, from /proc/self/status. */
    private fun androidGroups(): List<Int> =
        File("/proc/self/status").readLines()
            .firstOrNull { it.startsWith("Groups:") }
            ?.substringAfter(':')
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.mapNotNull { it.toIntOrNull() }
            .orEmpty()

    /**
     * Lines to append to /etc/group so every id in [gids] has a name. Without
     * them bash and id print "cannot find name for group ID".
     */
    fun missingGroupLines(groupFile: String, gids: List<Int>): String {
        val known = groupFile.lineSequence().mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
        return gids.distinct().filter { it !in known }.joinToString("") { "android_$it:x:$it:\n" }
    }
}
