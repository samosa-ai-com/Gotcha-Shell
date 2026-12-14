package com.gotcha.shell.runtime

/**
 * The smallest JSON reader the runtime endpoint needs: a flat object whose
 * values are strings. There is deliberately no general JSON library here.
 * The reply is three fields from one endpoint we control, and a reader that
 * cannot represent arrays, numbers or nesting cannot be talked into
 * producing anything but those three strings.
 *
 * Anything unexpected — a non-string value, a duplicate key, a truncated
 * object, an escape we do not understand — is refused as a malformed answer
 * rather than guessed at. The caller validates the values themselves.
 */
internal object JsonStrings {

    fun parseObject(text: String): Map<String, String> {
        check(text.length <= MAX_LENGTH) { "The JSON answer is too long" }
        return Reader(text).read()
    }

    private class Reader(private val text: String) {
        private var pos = 0

        fun read(): Map<String, String> {
            skipWhitespace()
            expect('{')
            val fields = LinkedHashMap<String, String>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return fields
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                check(peek() == '"') { "Field \"$key\" is not a string" }
                val value = readString()
                check(fields.put(key, value) == null) { "Duplicate field \"$key\"" }
                skipWhitespace()
                when (next()) {
                    ',' -> Unit
                    '}' -> return fields
                    else -> fail("expected , or }")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return out.toString()
                    '\\' -> out.append(readEscape())
                    else -> {
                        check(c >= ' ') { "Control character in a string" }
                        out.append(c)
                    }
                }
            }
        }

        private fun readEscape(): Char = when (val c = next()) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> readUnicode()
            else -> fail("unsupported escape \\$c")
        }

        private fun readUnicode(): Char {
            var value = 0
            repeat(HEX_DIGITS) {
                val digit = Character.digit(next(), HEX_RADIX)
                check(digit >= 0) { "Bad \\u escape" }
                value = value * HEX_RADIX + digit
            }
            return value.toChar()
        }

        private fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
            if (pos >= text.length) fail("unexpected end")
        }

        private fun peek(): Char {
            if (pos >= text.length) fail("unexpected end")
            return text[pos]
        }

        private fun next(): Char {
            val c = peek()
            pos++
            return c
        }

        private fun expect(c: Char) {
            if (next() != c) fail("expected '$c'")
        }

        private fun fail(message: String): Nothing = error("Bad JSON: $message at $pos")
    }

    private const val MAX_LENGTH = 8 * 1024
    private const val HEX_RADIX = 16
    private const val HEX_DIGITS = 4
}
