package com.lldroid.agent

/**
 * Terminal text accumulator for read-only command output.
 *
 * It strips ANSI CSI/OSC sequences, applies carriage returns and backspaces,
 * drops control characters, and keeps only the tail of very large output.
 * Chunks may split escape sequences; the parser state survives between calls.
 */
class TerminalBuffer(private val maxChars: Int = 256_000) {
    private val out = StringBuilder()
    private var state = State.NORMAL
    private var oscEsc = false
    private var pendingCr = false

    var truncated: Boolean = false
        private set

    fun append(text: CharSequence) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (pendingCr) {
                if (c == '\n') {
                    // CRLF is a normal line break, not "erase the line".
                    out.append('\n')
                    pendingCr = false
                    i++
                    continue
                }
                pendingCr = false
                carriageReturn()
            }
            when (state) {
                State.NORMAL -> when {
                    c == '\u001b' -> state = State.ESC
                    c == '\r' -> pendingCr = true
                    c == '\b' -> backspace()
                    c == '\n' -> out.append('\n')
                    c == '\t' -> out.append('\t')
                    c.code < 0x20 || c.code == 0x7f -> Unit
                    else -> out.append(c)
                }
                State.ESC -> when (c) {
                    '[' -> state = State.CSI
                    ']' -> {
                        state = State.OSC
                        oscEsc = false
                    }
                    else -> state = State.NORMAL
                }
                State.CSI -> {
                    // Final byte of a CSI sequence is in @..~.
                    if (c.code in 0x40..0x7e) state = State.NORMAL
                }
                State.OSC -> when {
                    c == '\u0007' -> state = State.NORMAL
                    oscEsc && c == '\\' -> {
                        state = State.NORMAL
                        oscEsc = false
                    }
                    else -> {
                        oscEsc = c == '\u001b'
                    }
                }
            }
            i++
        }
        trim()
    }

    fun text(): String = out.toString()

    fun clear() {
        out.setLength(0)
        state = State.NORMAL
        oscEsc = false
        pendingCr = false
        truncated = false
    }

    private fun carriageReturn() {
        val lastNewline = out.lastIndexOf("\n")
        if (lastNewline >= 0) {
            out.setLength(lastNewline + 1)
        } else {
            out.setLength(0)
        }
    }

    private fun backspace() {
        if (out.isNotEmpty() && out[out.length - 1] != '\n') {
            out.setLength(out.length - 1)
        }
    }

    private fun trim() {
        if (out.length <= maxChars) return
        truncated = true
        while (out.length > maxChars) {
            val newline = out.indexOf("\n")
            if (newline < 0) {
                // No line breaks at all: keep the tail instead of blanking.
                out.delete(0, out.length - maxChars)
                break
            }
            out.delete(0, newline + 1)
        }
    }

    private enum class State { NORMAL, ESC, CSI, OSC }

    companion object {
        fun sanitize(text: CharSequence, maxChars: Int = 200_000): String {
            val buffer = TerminalBuffer(maxChars)
            buffer.append(text)
            return buffer.text()
        }
    }
}
