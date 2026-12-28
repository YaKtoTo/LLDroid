package com.lldroid.agent.connector

/** Локальная политика коннектора: лимиты и запреты. */
object ConnectorPolicy {
    private val SHELL_DENY = listOf(
        // rm с любым абсолютным путём (включая /storage/..., /data/...),
        // а не только с «голым» /.
        Regex("""\brm\b[^\n;|&]*?\s/(?:\S|$)"""),
        Regex("""\bdd\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsu\b"""),
        Regex("""\b(sudo|run-as)\b"""),
        Regex(
            """\b(reboot|shutdown|halt|poweroff|mkfs|mke2fs|mount|umount)\b""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(""":\s*\(\s*\)\s*\{"""),
        Regex("""\b(chmod|chown)\b[^\n;|&]*?\s/(?:\S|$)"""),
        Regex("""\bpm\s+(uninstall|clear)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsettings\s+put\b""", RegexOption.IGNORE_CASE),
        Regex("""\bcontent\s+delete\b""", RegexOption.IGNORE_CASE),
    )

    private val PACKAGE_RE = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")

    fun validateShellCommand(command: String) {
        if (command.isBlank()) {
            throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                "command must not be empty",
            )
        }
        val normalized = command
            .replace(Regex("""\$\{?IFS\}?"""), " ")
            .replace(Regex("""\s+"""), " ")
        if (SHELL_DENY.any { it.containsMatchIn(normalized) }) {
            throw ConnectorException(
                ConnectorErrors.FORBIDDEN,
                "Command is blocked by the connector policy",
            )
        }
    }

    fun validatePackageName(name: String) {
        if (!PACKAGE_RE.matches(name)) {
            throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                "Invalid package name",
            )
        }
    }
}

class ConnectorRateLimiter(
    private val limit: Int = 30,
    private val windowMs: Long = 1000,
) {
    private val timestamps = ArrayDeque<Long>()

    @Synchronized
    fun allow(): Boolean {
        val now = System.currentTimeMillis()
        while (timestamps.isNotEmpty() && timestamps.first() <= now - windowMs) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= limit) return false
        timestamps.addLast(now)
        return true
    }
}
