package com.gotcha.shell

import com.gotcha.shell.runtime.RootfsConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class RootfsConfigTest {
    private val base = "root:x:0:\nusers:x:100:\n"

    @Test fun `adds only unknown groups once`() =
        assertEquals("android_3003:x:3003:\n", RootfsConfig.missingGroupLines(base, listOf(0, 3003, 3003)))

    @Test fun `nothing missing`() = assertEquals("", RootfsConfig.missingGroupLines(base, listOf(100)))

    @Test fun `falls back to public resolvers`() =
        assertEquals("nameserver 1.1.1.1\nnameserver 8.8.8.8\n", RootfsConfig.resolvConf(emptyList()))

    @Test fun `keeps at most three distinct servers`() = assertEquals(
        "nameserver 10.0.0.1\nnameserver fd00::1\nnameserver 10.0.0.2\n",
        RootfsConfig.resolvConf(listOf("10.0.0.1", "fd00::1", "10.0.0.1", "10.0.0.2", "10.0.0.3")),
    )
}
