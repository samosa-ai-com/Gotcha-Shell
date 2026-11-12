package com.gotcha.shell

import com.gotcha.shell.runtime.RootfsConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class RootfsConfigTest {
    private val base = "root:x:0:\nusers:x:100:\n"

    @Test fun `adds only unknown groups once`() =
        assertEquals("android_3003:x:3003:\n", RootfsConfig.missingGroupLines(base, listOf(0, 3003, 3003)))

    @Test fun `nothing missing`() = assertEquals("", RootfsConfig.missingGroupLines(base, listOf(100)))
}
