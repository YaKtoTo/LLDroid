package com.lldroid.agent.debian

/**
 * Removes Android bionic linker diagnostics that appear only when the qemu
 * runner is used.
 *
 * Inside PRoot the qemu process is a host binary, so its paths are translated
 * into the guest rootfs. Bionic then cannot read `/linkerconfig/ld.config.txt`
 * and prints
 * `WARNING: linker: Warning: failed to find generated linker configuration ...`
 * on every guest exec. The fallback works without that file, so the line is
 * dropped to keep command output and install logs readable.
 *
 * Output is processed line by line (`\n` and `\r`), so a warning that is split
 * across read() chunks is still removed.
 */
class DebianOutputFilter(
    private val noise: List<String> = DEFAULT_NOISE,
) {
    private val pending = StringBuilder()

    /** Filters [chunk] and returns the text that should be shown to the guest user. */
    fun accept(chunk: String): String {
        if (chunk.isEmpty()) return ""
        pending.append(chunk)
        val out = StringBuilder(pending.length)
        var start = 0
        while (true) {
            val end = indexOfLineEnd(start)
            if (end < 0) break
            val line = pending.substring(start, end)
            val terminator = pending[end]
            if (!isNoise(line)) out.append(line).append(terminator)
            start = end + 1
        }
        pending.delete(0, start)
        if (pending.length > MAX_PENDING_LINE) {
            val overflow = pending.toString()
            pending.setLength(0)
            if (!isNoise(overflow)) out.append(overflow)
        }
        return out.toString()
    }

    /** Flushes a buffered partial line at end of stream. */
    fun flush(): String {
        if (pending.isEmpty()) return ""
        val tail = pending.toString()
        pending.setLength(0)
        if (tail.isEmpty() || isNoise(tail)) return ""
        // Drop a long partial warning line, but keep short ordinary output
        // such as "failed" that merely happens to be a prefix of noise.
        if (tail.length >= MIN_NOISE_PREFIX && noise.any { it.startsWith(tail) }) return ""
        return tail
    }

    private fun indexOfLineEnd(from: Int): Int {
        for (index in from until pending.length) {
            val char = pending[index]
            if (char == '\n' || char == '\r') return index
        }
        return -1
    }

    private fun isNoise(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return false
        return noise.any { trimmed.contains(it) }
    }

    companion object {
        private const val MAX_PENDING_LINE = 64 * 1024
        private const val MIN_NOISE_PREFIX = 24
        private val DEFAULT_NOISE = listOf(
            "failed to find generated linker configuration",
        )
    }
}
