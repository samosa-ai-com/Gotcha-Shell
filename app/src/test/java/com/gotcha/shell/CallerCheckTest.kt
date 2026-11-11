package com.gotcha.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallerCheckTest {
    private val pinned = setOf("aa11", "bb22")

    @Test fun `single pinned signer passes`() = assertTrue(CallerCheck.isPinned(listOf("AA:11"), pinned))

    @Test fun `unknown signer fails`() = assertFalse(CallerCheck.isPinned(listOf("cc33"), pinned))

    @Test fun `no signers fails`() = assertFalse(CallerCheck.isPinned(emptyList(), pinned))

    @Test fun `every signer must be pinned`() =
        assertFalse(CallerCheck.isPinned(listOf("aa11", "cc33"), pinned))

    @Test fun `sha256 hex is lowercase and 64 chars`() {
        val hex = CallerCheck.sha256Hex("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex)
    }
}
