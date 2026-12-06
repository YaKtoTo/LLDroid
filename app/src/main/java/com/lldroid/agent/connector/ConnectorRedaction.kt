package com.lldroid.agent.connector

/** Единая redaction-политика для password/2FA-полей. */
object ConnectorRedaction {
    const val MARKER = "[redacted]"

    fun text(isPassword: Boolean, value: String?): String =
        if (isPassword) MARKER else value.orEmpty()
}
