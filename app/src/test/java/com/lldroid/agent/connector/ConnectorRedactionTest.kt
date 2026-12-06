package com.lldroid.agent.connector

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectorRedactionTest {
    @Test
    fun passwordFieldsAreRedacted() {
        assertEquals(ConnectorRedaction.MARKER, ConnectorRedaction.text(true, "123456"))
        assertEquals(ConnectorRedaction.MARKER, ConnectorRedaction.text(true, null))
    }

    @Test
    fun normalFieldsKeepTheirText() {
        assertEquals("hello", ConnectorRedaction.text(false, "hello"))
        assertEquals("", ConnectorRedaction.text(false, null))
    }
}
