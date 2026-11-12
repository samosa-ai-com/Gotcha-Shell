package com.gotcha.shell

import com.gotcha.shell.runtime.Utf8
import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8Test {
    private fun cut(s: String, drop: Int): Int {
        val b = s.toByteArray()
        return Utf8.completePrefixLength(b.copyOf(b.size - drop))
    }

    @Test fun `ascii is whole`() = assertEquals(3, Utf8.completePrefixLength("abc".toByteArray()))

    @Test fun `complete multibyte is whole`() = assertEquals(5, Utf8.completePrefixLength("a€b".toByteArray()))

    @Test fun `split three byte char is cut before it`() = assertEquals(1, cut("a€", 1))

    @Test fun `split four byte char is cut before it`() = assertEquals(2, cut("ab😀", 2))

    @Test fun `empty input`() = assertEquals(0, Utf8.completePrefixLength(ByteArray(0)))

    @Test fun `lone partial char is returned whole so readers advance`() =
        assertEquals(2, Utf8.completePrefixLength("€".toByteArray().copyOf(2)))
}
