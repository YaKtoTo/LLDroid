package com.lldroid.agent.connector

import java.util.Locale

data class ConnectorFieldHints(
    val isPassword: Boolean = false,
    val isEditable: Boolean = false,
    val inputType: Int = 0,
    val maxTextLength: Int = -1,
    val autofillHints: List<String> = emptyList(),
    val viewId: String = "",
    val hintText: String = "",
    val contentDescription: String = "",
)

/** Единая redaction-политика для password/OTP/2FA-полей. */
object ConnectorRedaction {
    const val MARKER = "[redacted]"

    private const val TYPE_CLASS_NUMBER = 0x2
    private const val TYPE_CLASS_PHONE = 0x3

    private val NON_WORD = Regex("[^a-z0-9а-я]+")
    private val CAMEL_BOUNDARY_LOWER = Regex("(?<=[a-zа-я])(?=[A-ZА-Я])")
    private val CAMEL_BOUNDARY_ACRONYM = Regex("(?<=[A-ZА-Я])(?=[A-ZА-Я][a-zа-я])")
    private val SENSITIVE_PHRASES = listOf(
        "otp",
        "one time",
        "verification",
        "2fa",
        "two factor",
        "auth code",
        "authentication code",
        "sms code",
        "passcode",
        "pin",
        "password",
        "passwd",
        "пароль",
        "код подтверждения",
        "код из смс",
        "одноразовый код",
        "пин код",
    )
    private val NUMERIC_GENERIC_OTP_PHRASES = listOf("code", "код", "пин")
    private val BENIGN_NUMERIC_PHRASES = listOf(
        "zip",
        "postal",
        "postcode",
        "quantity",
        "amount",
        "price",
        "age",
        "year",
        "birth",
        "phone",
        "mobile",
        "number",
        "count",
        "search",
    )
    private val SENSITIVE_AUTOFILL = setOf(
        "password",
        "newpassword",
        "otp",
        "smsotpcode",
        "onetimecode",
        "creditcardnumber",
        "creditcardsecuritycode",
    )

    fun isSensitive(hints: ConnectorFieldHints): Boolean {
        if (hints.isPassword) return true
        if (hints.autofillHints.any { normalize(it).replace(" ", "") in SENSITIVE_AUTOFILL }) {
            return true
        }
        if (matches(hints.viewId, SENSITIVE_PHRASES)) return true
        if (matches(hints.hintText, SENSITIVE_PHRASES)) return true
        if (matches(hints.contentDescription, SENSITIVE_PHRASES)) return true

        val inputClass = hints.inputType and 0xF
        val numeric = hints.isEditable &&
            (inputClass == TYPE_CLASS_NUMBER || inputClass == TYPE_CLASS_PHONE)
        if (!numeric) return false

        val label = "${hints.viewId} ${hints.hintText} ${hints.contentDescription}"
        // Явные OTP-фразы (verification/SMS code/код подтверждения и т.п.)
        // важнее benign-слов вроде phone/number: «phone verification code»
        // должен редактироваться.
        if (matches(label, SENSITIVE_PHRASES)) return true
        if (matches(label, BENIGN_NUMERIC_PHRASES)) return false
        if (matches(label, NUMERIC_GENERIC_OTP_PHRASES)) return true
        return hints.maxTextLength in 4..8
    }

    fun text(sensitive: Boolean, value: String?): String =
        if (sensitive) MARKER else value.orEmpty()

    private fun matches(value: String, phrases: List<String>): Boolean {
        val normalized = normalize(value)
        if (normalized.isEmpty()) return false
        val padded = " $normalized "
        return phrases.any { padded.contains(" $it ") }
    }

    private fun normalize(value: String): String =
        value
            .replace(CAMEL_BOUNDARY_LOWER, " ")
            .replace(CAMEL_BOUNDARY_ACRONYM, " ")
            .lowercase(Locale.ROOT)
            .replace(NON_WORD, " ")
            .trim()
}
