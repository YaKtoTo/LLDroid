package com.lldroid.agent.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorRedactionTest {
    private val number = 0x2

    @Test
    fun passwordFieldsAreRedacted() {
        assertTrue(ConnectorRedaction.isSensitive(ConnectorFieldHints(isPassword = true)))
        assertEquals(ConnectorRedaction.MARKER, ConnectorRedaction.text(true, "123456"))
    }

    @Test
    fun otpFieldsAreRedactedByAutofillHint() {
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(autofillHints = listOf("smsOTPCode")),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(autofillHints = listOf("oneTimeCode")),
            ),
        )
    }

    @Test
    fun otpFieldsAreRedactedByLabelOrId() {
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(isEditable = true, hintText = "Verification code"),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(isEditable = true, viewId = "com.example:id/otp_input"),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(isEditable = true, contentDescription = "2FA code"),
            ),
        )
    }

    @Test
    fun numericOtpFieldsAreRedacted() {
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = 6,
                    hintText = "Code",
                ),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = 6,
                ),
            ),
        )
    }

    @Test
    fun cyrillicLabelsAreRedacted() {
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(isEditable = true, hintText = "Код подтверждения"),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(isEditable = true, hintText = "Пароль"),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(isEditable = true, hintText = "Одноразовый код"),
            ),
        )
    }

    @Test
    fun ordinaryFieldsStayReadable() {
        assertFalse(ConnectorRedaction.isSensitive(ConnectorFieldHints(hintText = "Email")))
        assertFalse(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = 5,
                    hintText = "ZIP code",
                ),
            ),
        )
        assertFalse(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = 4,
                    hintText = "Year",
                ),
            ),
        )
        assertFalse(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = 10,
                ),
            ),
        )
        assertEquals("hello", ConnectorRedaction.text(false, "hello"))
        assertEquals("", ConnectorRedaction.text(false, null))
    }

    @Test
    fun camelCaseViewIdsAreRedacted() {
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    viewId = "com.example:id/otpEditText",
                ),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    viewId = "etPassword",
                ),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    contentDescription = "OTPEditText",
                ),
            ),
        )
    }

    @Test
    fun explicitOtpPhraseWinsOverBenignNumericPhrase() {
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = -1,
                    hintText = "Enter phone verification code",
                ),
            ),
        )
        assertTrue(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = -1,
                    hintText = "SMS code",
                ),
            ),
        )
        assertFalse(
            ConnectorRedaction.isSensitive(
                ConnectorFieldHints(
                    isEditable = true,
                    inputType = number,
                    maxTextLength = 5,
                    hintText = "ZIP code",
                ),
            ),
        )
    }
}
