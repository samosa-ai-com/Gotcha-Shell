package com.gotcha.shell.runtime

/** Helpers for cutting byte streams without splitting UTF-8 characters. */
object Utf8 {
    private const val MAX_SEQUENCE = 4
    private const val BYTE_MASK = 0xFF
    private const val CONTINUATION_MASK = 0xC0
    private const val CONTINUATION = 0x80
    private const val LEAD2_MASK = 0xE0
    private const val LEAD2 = 0xC0
    private const val LEAD3_MASK = 0xF0
    private const val LEAD3 = 0xE0
    private const val LEAD4_MASK = 0xF8
    private const val LEAD4 = 0xF0

    /**
     * Length of the longest prefix of [bytes] that does not end inside a
     * multi-byte character. Invalid input is not repaired, and a chunk that
     * would come out empty is returned whole so a reader always advances.
     */
    fun completePrefixLength(bytes: ByteArray): Int {
        val size = bytes.size
        // Find the start of the last character within the final 4 bytes.
        var i = size - 1
        while (i >= 0 && size - i <= MAX_SEQUENCE && (bytes[i].toInt() and CONTINUATION_MASK) == CONTINUATION) i--
        if (i < 0 || size - i > MAX_SEQUENCE) return size
        val lead = bytes[i].toInt() and BYTE_MASK
        // Sequence length from the lead byte's high bits: 110xxxxx is 2,
        // 1110xxxx is 3, 11110xxx is 4.
        val needed = listOf(LEAD2_MASK to LEAD2, LEAD3_MASK to LEAD3, LEAD4_MASK to LEAD4)
            .indexOfFirst { (mask, value) -> lead and mask == value } + 2
        val length = if (needed < 2) 1 else needed
        val complete = if (size - i >= length) size else i
        return if (complete == 0) size else complete
    }
}
