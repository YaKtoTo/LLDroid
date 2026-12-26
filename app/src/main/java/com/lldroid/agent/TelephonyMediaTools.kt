package com.lldroid.agent

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Телефония и медиа: валидация номеров/SMS, чистые спецификации Intent'ов,
 * матрица разрешений и capability-статусы, абстракции захвата фото/аудио и
 * безопасная работа с файлами захвата.
 *
 * Чистая часть (без Android API) полностью покрыта JVM-тестами.
 * Android-обвязка в конце файла превращает спецификации в реальные Intent'ы.
 */

// ---------------------------------------------------------------------------
// Структурированные ошибки и результат
// ---------------------------------------------------------------------------

enum class TelephonyErrorCode {
    EMPTY_PHONE,
    INVALID_PHONE,
    PHONE_TOO_SHORT,
    PHONE_TOO_LONG,
    EMPTY_RECIPIENTS,
    TOO_MANY_RECIPIENTS,
    EMPTY_SMS_TEXT,
    SMS_TEXT_TOO_LONG,
    INVALID_SMS_TEXT,
    CALL_ACTION_BLOCKED,
    PERMISSION_NOT_DECLARED,
    PERMISSION_NOT_GRANTED,
    NO_HANDLER,
    CAPABILITY_UNAVAILABLE,
    SERVICE_UNAVAILABLE,
    INTENT_FAILED,
    INVALID_ARGUMENT,
    INVALID_CAPTURE_ID,
    INVALID_FILE_NAME,
    PATH_NOT_ALLOWED,
    INVALID_FILE_EXTENSION,
    EMPTY_CAPTURE,
    INVALID_DURATION,
    CAPTURE_LIMIT_EXCEEDED,
    CAPTURE_BUSY,
    CAPTURE_NOT_ACTIVE,
}

data class TelephonyError(
    val code: TelephonyErrorCode,
    val message: String,
    val hint: String? = null,
    val details: Map<String, String> = emptyMap(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", false)
        put("code", code.name)
        put("message", message)
        if (hint != null) put("hint", hint)
        if (details.isNotEmpty()) {
            val obj = JSONObject()
            details.forEach { (key, value) -> obj.put(key, value) }
            put("details", obj)
        }
    }

    fun toDisplayString(): String = buildString {
        append("ERROR[").append(code.name).append("]: ").append(message)
        if (hint != null) append(". Hint: ").append(hint)
    }
}

sealed class TelephonyResult<out T> {
    data class Success<T>(val value: T) : TelephonyResult<T>()
    data class Failure(val error: TelephonyError) : TelephonyResult<Nothing>()
}

fun <T> TelephonyResult<T>.valueOrNull(): T? =
    (this as? TelephonyResult.Success)?.value

fun <T> TelephonyResult<T>.errorOrNull(): TelephonyError? =
    (this as? TelephonyResult.Failure)?.error

private fun failure(
    code: TelephonyErrorCode,
    message: String,
    hint: String? = null,
    details: Map<String, String> = emptyMap(),
): TelephonyResult.Failure =
    TelephonyResult.Failure(TelephonyError(code, message, hint, details))

// ---------------------------------------------------------------------------
// Телефонные номера
// ---------------------------------------------------------------------------

data class NormalizedPhone(
    /** Каноническая запись: "+" + цифры для международного, иначе просто цифры. */
    val formatted: String,
    /** Только цифры, без "+" и разделителей. */
    val digits: String,
    val hasCountryCode: Boolean,
)

object PhoneNumbers {
    const val MIN_LOCAL_DIGITS = 3
    const val MIN_INTERNATIONAL_DIGITS = 7
    const val MAX_DIGITS = 15
    private const val MAX_RAW_LENGTH = 40
    private val allowedChars = Regex("^[+]?[0-9 ().-]+$")

    /**
     * Валидирует и нормализует номер: допускает пробелы, дефисы, точки и скобки,
     * "+" только первым символом. Локальные номера: 3..15 цифр,
     * международные ("+"): 7..15 цифр (E.164).
     */
    fun normalize(raw: String): TelephonyResult<NormalizedPhone> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return failure(TelephonyErrorCode.EMPTY_PHONE, "Phone number is empty")
        }
        if (trimmed.length > MAX_RAW_LENGTH) {
            return failure(
                TelephonyErrorCode.INVALID_PHONE,
                "Phone number is too long as text (${trimmed.length} chars)",
                hint = "Use digits with an optional leading + and separators",
            )
        }
        val plusIndex = trimmed.indexOf('+')
        if (plusIndex > 0 || trimmed.indexOf('+', plusIndex + 1) >= 0) {
            return failure(
                TelephonyErrorCode.INVALID_PHONE,
                "'+' is only allowed as the first character",
            )
        }
        if (!allowedChars.matches(trimmed)) {
            return failure(
                TelephonyErrorCode.INVALID_PHONE,
                "Phone number contains unsupported characters",
                hint = "Allowed: digits, leading +, spaces, -, (, ), .",
            )
        }
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it in '0'..'9' }
        if (hasPlus && digits.length < MIN_INTERNATIONAL_DIGITS) {
            return failure(
                TelephonyErrorCode.PHONE_TOO_SHORT,
                "International phone number has too few digits (${digits.length}; min $MIN_INTERNATIONAL_DIGITS)",
            )
        }
        if (!hasPlus && digits.length < MIN_LOCAL_DIGITS) {
            return failure(
                TelephonyErrorCode.PHONE_TOO_SHORT,
                "Phone number has too few digits (${digits.length}; min $MIN_LOCAL_DIGITS)",
            )
        }
        if (digits.length > MAX_DIGITS) {
            return failure(
                TelephonyErrorCode.PHONE_TOO_LONG,
                "Phone number has too many digits (${digits.length}; max $MAX_DIGITS)",
            )
        }
        val formatted = if (hasPlus) "+$digits" else digits
        return TelephonyResult.Success(NormalizedPhone(formatted, digits, hasPlus))
    }
}

// ---------------------------------------------------------------------------
// SMS
// ---------------------------------------------------------------------------

object SmsValidator {
    const val MAX_TEXT_CHARS = 1600
    const val MAX_RECIPIENTS = 20

    fun validateText(raw: String): TelephonyResult<String> {
        if (raw.isEmpty() || raw.isBlank()) {
            return failure(TelephonyErrorCode.EMPTY_SMS_TEXT, "SMS text is empty")
        }
        if (raw.length > MAX_TEXT_CHARS) {
            return failure(
                TelephonyErrorCode.SMS_TEXT_TOO_LONG,
                "SMS text is too long (${raw.length} chars; max $MAX_TEXT_CHARS)",
                details = mapOf(
                    "length" to raw.length.toString(),
                    "max" to MAX_TEXT_CHARS.toString(),
                ),
            )
        }
        val badIndex = raw.withIndex().firstOrNull { (_, ch) ->
            ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t'
        }?.index
        if (badIndex != null) {
            return failure(
                TelephonyErrorCode.INVALID_SMS_TEXT,
                "SMS text contains a control character at index $badIndex",
                details = mapOf("index" to badIndex.toString()),
            )
        }
        return TelephonyResult.Success(raw)
    }

    /** Разбирает строку получателей через запятую, точку с запятой или перевод строки. */
    fun parseRecipients(raw: String): TelephonyResult<List<NormalizedPhone>> {
        val parts = raw.split(Regex("[,;\\n\\r]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            return failure(TelephonyErrorCode.EMPTY_RECIPIENTS, "No SMS recipients provided")
        }
        return normalizeRecipients(parts)
    }

    fun normalizeRecipients(rawList: List<String>): TelephonyResult<List<NormalizedPhone>> {
        if (rawList.isEmpty()) {
            return failure(TelephonyErrorCode.EMPTY_RECIPIENTS, "No SMS recipients provided")
        }
        if (rawList.size > MAX_RECIPIENTS) {
            return failure(
                TelephonyErrorCode.TOO_MANY_RECIPIENTS,
                "Too many SMS recipients (${rawList.size}; max $MAX_RECIPIENTS)",
                details = mapOf(
                    "count" to rawList.size.toString(),
                    "max" to MAX_RECIPIENTS.toString(),
                ),
            )
        }
        val normalized = ArrayList<NormalizedPhone>(rawList.size)
        rawList.forEachIndexed { index, raw ->
            when (val result = PhoneNumbers.normalize(raw)) {
                is TelephonyResult.Success -> normalized += result.value
                is TelephonyResult.Failure -> return TelephonyResult.Failure(
                    result.error.copy(
                        details = result.error.details + ("index" to index.toString()),
                    ),
                )
            }
        }
        return TelephonyResult.Success(normalized)
    }
}

// ---------------------------------------------------------------------------
// Разрешения и capability-статусы
// ---------------------------------------------------------------------------

enum class AppPermission(val key: String, val androidName: String) {
    SEND_SMS("send_sms", "android.permission.SEND_SMS"),
    READ_SMS("read_sms", "android.permission.READ_SMS"),
    CALL_PHONE("call_phone", "android.permission.CALL_PHONE"),
    CAMERA("camera", "android.permission.CAMERA"),
    RECORD_AUDIO("record_audio", "android.permission.RECORD_AUDIO"),
    ;

    companion object {
        fun fromAndroidName(name: String): AppPermission? =
            values().firstOrNull { it.androidName == name }
    }
}

enum class PermissionState { GRANTED, NOT_GRANTED, NOT_DECLARED }

data class PermissionSnapshot(
    /** Разрешения, объявленные в AndroidManifest (requestedPermissions). */
    val declared: Set<AppPermission>,
    /** Разрешения, реально выданные пользователем. */
    val granted: Set<AppPermission>,
) {
    fun state(permission: AppPermission): PermissionState = when {
        permission !in declared -> PermissionState.NOT_DECLARED
        permission in granted -> PermissionState.GRANTED
        else -> PermissionState.NOT_GRANTED
    }

    fun missing(required: Set<AppPermission>): List<AppPermission> =
        required.filter { state(it) != PermissionState.GRANTED }
            .sortedBy { it.ordinal }
}

object Permissions {
    fun check(snapshot: PermissionSnapshot, permission: AppPermission): TelephonyResult<Unit> =
        checkAll(snapshot, setOf(permission))

    fun checkAll(
        snapshot: PermissionSnapshot,
        required: Set<AppPermission>,
    ): TelephonyResult<Unit> {
        if (required.isEmpty()) return TelephonyResult.Success(Unit)
        val missing = snapshot.missing(required)
        if (missing.isEmpty()) return TelephonyResult.Success(Unit)
        val undeclared = missing.filter {
            snapshot.state(it) == PermissionState.NOT_DECLARED
        }
        val denied = missing.filter { snapshot.state(it) == PermissionState.NOT_GRANTED }
        val details = mapOf(
            "missing" to missing.joinToString(",") { it.key },
            "undeclared" to undeclared.joinToString(",") { it.key },
            "denied" to denied.joinToString(",") { it.key },
        )
        return if (undeclared.isNotEmpty()) {
            failure(
                TelephonyErrorCode.PERMISSION_NOT_DECLARED,
                "Permissions not declared in AndroidManifest: " +
                    undeclared.joinToString(", ") { it.key },
                hint = "Integrate manifest permissions or use intent handoff " +
                    "(SMS composer / dialer), which needs no dangerous permission",
                details = details,
            )
        } else {
            failure(
                TelephonyErrorCode.PERMISSION_NOT_GRANTED,
                "Permissions not granted: ${denied.joinToString(", ") { it.key }}",
                hint = "Ask the user to grant permissions in system settings",
                details = details,
            )
        }
    }

    fun checkSpec(
        snapshot: PermissionSnapshot,
        spec: IntentSpec,
    ): TelephonyResult<Unit> = checkAll(snapshot, spec.requiredPermissions)
}

enum class Capability {
    SMS_COMPOSE,
    SMS_INBOX_VIEW,
    SMS_DIRECT_SEND,
    PHONE_DIAL,
    PHONE_DIRECT_CALL,
    PHOTO_CAPTURE,
    AUDIO_RECORD,
}

enum class CapabilityState {
    READY,
    NEEDS_PERMISSION,
    NOT_DECLARED,
    UNAVAILABLE,
}

data class CapabilityEnvironment(
    val permissions: PermissionSnapshot,
    val hasSmsHandler: Boolean = true,
    val hasDialHandler: Boolean = true,
    val hasCameraHardware: Boolean = true,
    val hasMicrophone: Boolean = true,
)

data class CapabilityStatus(
    val capability: Capability,
    val state: CapabilityState,
    val requiredPermissions: Set<AppPermission>,
    val missingPermissions: List<AppPermission>,
    val error: TelephonyError? = null,
    val note: String? = null,
) {
    val available: Boolean get() = state == CapabilityState.READY

    fun toJson(): JSONObject = JSONObject().apply {
        put("capability", capability.name)
        put("state", state.name)
        put("available", available)
        put("required", JSONArray(requiredPermissions.sortedBy { it.ordinal }.map { it.key }))
        put("missing", JSONArray(missingPermissions.map { it.key }))
        if (error != null) put("error", error.toJson())
        if (note != null) put("note", note)
    }
}

object Capabilities {
    fun requiredPermissions(capability: Capability): Set<AppPermission> = when (capability) {
        Capability.SMS_COMPOSE, Capability.PHONE_DIAL -> emptySet()
        Capability.SMS_INBOX_VIEW -> setOf(AppPermission.READ_SMS)
        Capability.SMS_DIRECT_SEND -> setOf(AppPermission.SEND_SMS)
        Capability.PHONE_DIRECT_CALL -> setOf(AppPermission.CALL_PHONE)
        Capability.PHOTO_CAPTURE -> setOf(AppPermission.CAMERA)
        Capability.AUDIO_RECORD -> setOf(AppPermission.RECORD_AUDIO)
    }

    private fun noteFor(capability: Capability): String? = when (capability) {
        Capability.SMS_COMPOSE ->
            "Opens the system SMS app with prefilled body; SEND_SMS is not required"
        Capability.SMS_INBOX_VIEW ->
            "On Android 10+ only the default SMS app has full inbox access; " +
                "prefer the SMS composer handoff"
        Capability.SMS_DIRECT_SEND ->
            "Sends via SmsManager and needs SEND_SMS; prefer the composer intent " +
                "so the user confirms sending"
        Capability.PHONE_DIAL ->
            "ACTION_DIAL prefills the number in the dialer; the user confirms the call"
        Capability.PHONE_DIRECT_CALL ->
            "ACTION_CALL needs CALL_PHONE and is blocked by default"
        Capability.PHOTO_CAPTURE ->
            "Uses CAMERA when declared; without it use the system camera intent handoff"
        Capability.AUDIO_RECORD ->
            "Short clips only (default max 30 seconds)"
    }

    fun evaluate(
        capability: Capability,
        env: CapabilityEnvironment,
    ): CapabilityStatus {
        val required = requiredPermissions(capability)
        val unavailableError: TelephonyError? = when (capability) {
            Capability.SMS_COMPOSE -> if (!env.hasSmsHandler) {
                TelephonyError(
                    TelephonyErrorCode.NO_HANDLER,
                    "No app can compose SMS (smsto:)",
                    "Install or enable an SMS app",
                )
            } else {
                null
            }
            Capability.PHONE_DIAL, Capability.PHONE_DIRECT_CALL -> if (!env.hasDialHandler) {
                TelephonyError(
                    TelephonyErrorCode.NO_HANDLER,
                    "No dialer app can handle tel:",
                    "Install or enable a dialer app",
                )
            } else {
                null
            }
            Capability.PHOTO_CAPTURE -> if (!env.hasCameraHardware) {
                TelephonyError(
                    TelephonyErrorCode.CAPABILITY_UNAVAILABLE,
                    "Camera hardware is not available",
                )
            } else {
                null
            }
            Capability.AUDIO_RECORD -> if (!env.hasMicrophone) {
                TelephonyError(
                    TelephonyErrorCode.CAPABILITY_UNAVAILABLE,
                    "Microphone hardware is not available",
                )
            } else {
                null
            }
            Capability.SMS_INBOX_VIEW, Capability.SMS_DIRECT_SEND -> null
        }
        if (unavailableError != null) {
            return CapabilityStatus(
                capability = capability,
                state = CapabilityState.UNAVAILABLE,
                requiredPermissions = required,
                missingPermissions = env.permissions.missing(required),
                error = unavailableError,
                note = noteFor(capability),
            )
        }
        return when (val check = Permissions.checkAll(env.permissions, required)) {
            is TelephonyResult.Success -> CapabilityStatus(
                capability = capability,
                state = CapabilityState.READY,
                requiredPermissions = required,
                missingPermissions = emptyList(),
                error = null,
                note = noteFor(capability),
            )
            is TelephonyResult.Failure -> {
                val state = if (check.error.code == TelephonyErrorCode.PERMISSION_NOT_DECLARED) {
                    CapabilityState.NOT_DECLARED
                } else {
                    CapabilityState.NEEDS_PERMISSION
                }
                CapabilityStatus(
                    capability = capability,
                    state = state,
                    requiredPermissions = required,
                    missingPermissions = env.permissions.missing(required),
                    error = check.error,
                    note = noteFor(capability),
                )
            }
        }
    }

    fun evaluateAll(env: CapabilityEnvironment): Map<Capability, CapabilityStatus> =
        Capability.values().associateWith { evaluate(it, env) }
}

// ---------------------------------------------------------------------------
// Чистые спецификации Intent'ов
// ---------------------------------------------------------------------------

data class IntentSpec(
    val action: String,
    val dataUri: String? = null,
    val mimeType: String? = null,
    val categories: Set<String> = emptySet(),
    val extras: Map<String, String> = emptyMap(),
    val requiredPermissions: Set<AppPermission> = emptySet(),
    val dangerous: Boolean = false,
    val label: String = action,
)

object TelephonyIntents {
    const val ACTION_SENDTO = "android.intent.action.SENDTO"
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_DIAL = "android.intent.action.DIAL"
    const val ACTION_CALL = "android.intent.action.CALL"
    const val ACTION_APPLICATION_DETAILS_SETTINGS =
        "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val EXTRA_SMS_BODY = "sms_body"
    const val SMS_INBOX_URI = "content://sms/inbox"
    private val packageNameRegex = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    /** SMS через системное приложение: ACTION_SENDTO smsto:, разрешения не нужны. */
    fun smsSend(rawNumber: String, text: String): TelephonyResult<IntentSpec> {
        val phone = when (val result = PhoneNumbers.normalize(rawNumber)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        val body = when (val result = SmsValidator.validateText(text)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        return TelephonyResult.Success(
            IntentSpec(
                action = ACTION_SENDTO,
                dataUri = "smsto:${phone.formatted}",
                extras = mapOf(EXTRA_SMS_BODY to body),
                requiredPermissions = emptySet(),
                dangerous = false,
                label = "sms_send",
            ),
        )
    }

    /** SMS нескольким получателям (через ";" в smsto:). Получатели уже нормализованы. */
    fun smsSendMany(
        recipients: List<NormalizedPhone>,
        text: String,
    ): TelephonyResult<IntentSpec> {
        if (recipients.isEmpty()) {
            return failure(TelephonyErrorCode.EMPTY_RECIPIENTS, "No SMS recipients provided")
        }
        if (recipients.size > SmsValidator.MAX_RECIPIENTS) {
            return failure(
                TelephonyErrorCode.TOO_MANY_RECIPIENTS,
                "Too many SMS recipients (${recipients.size}; max ${SmsValidator.MAX_RECIPIENTS})",
                details = mapOf(
                    "count" to recipients.size.toString(),
                    "max" to SmsValidator.MAX_RECIPIENTS.toString(),
                ),
            )
        }
        val body = when (val result = SmsValidator.validateText(text)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        val uri = "smsto:" + recipients.joinToString(";") { it.formatted }
        return TelephonyResult.Success(
            IntentSpec(
                action = ACTION_SENDTO,
                dataUri = uri,
                extras = mapOf(EXTRA_SMS_BODY to body),
                requiredPermissions = emptySet(),
                dangerous = false,
                label = "sms_send_many",
            ),
        )
    }

    /** Открыть входящие SMS; требует READ_SMS (на Android 10+ доступ ограничен). */
    fun smsViewInbox(): IntentSpec = IntentSpec(
        action = ACTION_VIEW,
        dataUri = SMS_INBOX_URI,
        requiredPermissions = setOf(AppPermission.READ_SMS),
        dangerous = false,
        label = "sms_view_inbox",
    )

    /** Набор номера в звонилке: ACTION_DIAL, опасных разрешений не требует. */
    fun dial(rawNumber: String): TelephonyResult<IntentSpec> {
        val phone = when (val result = PhoneNumbers.normalize(rawNumber)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        return TelephonyResult.Success(
            IntentSpec(
                action = ACTION_DIAL,
                dataUri = "tel:${phone.formatted}",
                requiredPermissions = emptySet(),
                dangerous = false,
                label = "dial",
            ),
        )
    }

    /**
     * Прямой звонок ACTION_CALL. По умолчанию запрещён:
     * нужно явно передать allowDirectCall=true и иметь CALL_PHONE.
     */
    fun directCall(
        rawNumber: String,
        allowDirectCall: Boolean = false,
    ): TelephonyResult<IntentSpec> {
        if (!allowDirectCall) {
            return failure(
                TelephonyErrorCode.CALL_ACTION_BLOCKED,
                "ACTION_CALL is disabled by default",
                hint = "Use dial() (ACTION_DIAL) so the user confirms the call",
            )
        }
        val phone = when (val result = PhoneNumbers.normalize(rawNumber)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        return TelephonyResult.Success(
            IntentSpec(
                action = ACTION_CALL,
                dataUri = "tel:${phone.formatted}",
                requiredPermissions = setOf(AppPermission.CALL_PHONE),
                dangerous = true,
                label = "direct_call",
            ),
        )
    }

    /** Настройки приложения — экран выдачи разрешений пользователем. */
    fun appDetailsSettings(packageName: String): TelephonyResult<IntentSpec> {
        if (!packageNameRegex.matches(packageName)) {
            return failure(
                TelephonyErrorCode.INVALID_ARGUMENT,
                "Invalid package name: '$packageName'",
            )
        }
        return TelephonyResult.Success(
            IntentSpec(
                action = ACTION_APPLICATION_DETAILS_SETTINGS,
                dataUri = "package:$packageName",
                label = "app_settings",
            ),
        )
    }
}

// ---------------------------------------------------------------------------
// Захват фото и короткой аудиозаписи: лимиты, файлы, состояние
// ---------------------------------------------------------------------------

enum class MediaCaptureKind(
    val id: String,
    val folder: String,
    val defaultExtension: String,
    val requiredPermission: AppPermission,
) {
    PHOTO("photo", "captures/photos", "jpg", AppPermission.CAMERA),
    AUDIO("audio", "captures/audio", "m4a", AppPermission.RECORD_AUDIO),
    ;

    val capability: Capability
        get() = when (this) {
            PHOTO -> Capability.PHOTO_CAPTURE
            AUDIO -> Capability.AUDIO_RECORD
        }
}

data class CaptureLimits(
    val maxPhotoBytes: Long = 5L * 1024 * 1024,
    val maxAudioBytes: Long = 2L * 1024 * 1024,
    val minAudioDurationMs: Long = 500L,
    val maxAudioDurationMs: Long = 30_000L,
    val maxStoredFiles: Int = 20,
    val allowedPhotoExtensions: Set<String> = setOf("jpg", "jpeg", "png"),
    val allowedAudioExtensions: Set<String> = setOf("m4a", "aac", "3gp", "wav", "opus"),
) {
    init {
        require(maxPhotoBytes > 0) { "maxPhotoBytes must be positive" }
        require(maxAudioBytes > 0) { "maxAudioBytes must be positive" }
        require(minAudioDurationMs > 0) { "minAudioDurationMs must be positive" }
        require(maxAudioDurationMs >= minAudioDurationMs) {
            "maxAudioDurationMs must be >= minAudioDurationMs"
        }
        require(maxStoredFiles > 0) { "maxStoredFiles must be positive" }
        require(allowedPhotoExtensions.isNotEmpty()) {
            "allowedPhotoExtensions must not be empty"
        }
        require(allowedAudioExtensions.isNotEmpty()) {
            "allowedAudioExtensions must not be empty"
        }
    }

    fun maxBytes(kind: MediaCaptureKind): Long = when (kind) {
        MediaCaptureKind.PHOTO -> maxPhotoBytes
        MediaCaptureKind.AUDIO -> maxAudioBytes
    }

    fun allowedExtensions(kind: MediaCaptureKind): Set<String> = when (kind) {
        MediaCaptureKind.PHOTO -> allowedPhotoExtensions
        MediaCaptureKind.AUDIO -> allowedAudioExtensions
    }.map { it.lowercase() }.toSet()

    companion object {
        val Default = CaptureLimits()
    }
}

data class CaptureArtifact(
    val kind: MediaCaptureKind,
    val fileName: String,
    val sizeBytes: Long,
    val durationMs: Long? = null,
)

object MediaFilePolicy {
    private val fileNameRegex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")

    /** Детерминированное безопасное имя файла захвата. */
    fun newFileName(kind: MediaCaptureKind, timestampMillis: Long): String {
        require(timestampMillis >= 0) { "timestampMillis must be non-negative" }
        return "${kind.id}_$timestampMillis.${kind.defaultExtension}"
    }

    fun validateFileName(
        fileName: String,
        kind: MediaCaptureKind,
        limits: CaptureLimits = CaptureLimits.Default,
    ): TelephonyResult<String> {
        if (fileName.isBlank()) {
            return failure(TelephonyErrorCode.INVALID_FILE_NAME, "File name is empty")
        }
        if (fileName.contains("..") ||
            fileName.contains('/') ||
            fileName.contains('\\') ||
            fileName.any { it.code < 0x20 }
        ) {
            return failure(
                TelephonyErrorCode.PATH_NOT_ALLOWED,
                "File name contains path separators or traversal: '$fileName'",
            )
        }
        if (!fileNameRegex.matches(fileName)) {
            return failure(
                TelephonyErrorCode.INVALID_FILE_NAME,
                "File name contains unsupported characters: '$fileName'",
                hint = "Allowed: letters, digits, '.', '_', '-'; must start with a letter or digit",
            )
        }
        val extension = fileName.substringAfterLast('.', "").lowercase()
        if (extension.isEmpty() || extension == fileName.lowercase()) {
            return failure(
                TelephonyErrorCode.INVALID_FILE_EXTENSION,
                "File has no extension: '$fileName'",
            )
        }
        val allowed = limits.allowedExtensions(kind)
        if (extension !in allowed) {
            return failure(
                TelephonyErrorCode.INVALID_FILE_EXTENSION,
                "Extension .$extension is not allowed for ${kind.id} capture",
                hint = "Allowed: ${allowed.sorted().joinToString(", ")}",
                details = mapOf(
                    "extension" to extension,
                    "allowed" to allowed.sorted().joinToString(","),
                ),
            )
        }
        return TelephonyResult.Success(fileName)
    }

    /** Собирает путь внутри baseDir, отклоняя обход каталога. */
    fun resolvePath(
        baseDir: String,
        fileName: String,
        kind: MediaCaptureKind,
        limits: CaptureLimits = CaptureLimits.Default,
    ): TelephonyResult<String> {
        if (baseDir.isBlank() || baseDir.any { it.code < 0x20 }) {
            return failure(
                TelephonyErrorCode.PATH_NOT_ALLOWED,
                "Base directory is empty or contains control characters",
            )
        }
        val normalizedBase = baseDir.replace('\\', '/').trimEnd('/')
        val segments = normalizedBase.split('/')
        if (segments.any { it == ".." }) {
            return failure(
                TelephonyErrorCode.PATH_NOT_ALLOWED,
                "Base directory must not contain '..'",
            )
        }
        val cleanName = when (val result = validateFileName(fileName, kind, limits)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        val fullPath = when {
            normalizedBase.isEmpty() && baseDir.startsWith("/") -> "/$cleanName"
            normalizedBase.isEmpty() -> return failure(
                TelephonyErrorCode.PATH_NOT_ALLOWED,
                "Base directory is not absolute or relative",
            )
            else -> "$normalizedBase/$cleanName"
        }
        return TelephonyResult.Success(fullPath)
    }

    /** Проверяет готовый артефакт захвата на пустоту, размер и длительность. */
    fun validateCapture(
        fileName: String,
        kind: MediaCaptureKind,
        sizeBytes: Long,
        durationMs: Long? = null,
        limits: CaptureLimits = CaptureLimits.Default,
    ): TelephonyResult<CaptureArtifact> {
        val cleanName = when (val result = validateFileName(fileName, kind, limits)) {
            is TelephonyResult.Success -> result.value
            is TelephonyResult.Failure -> return result
        }
        if (sizeBytes <= 0) {
            return failure(
                TelephonyErrorCode.EMPTY_CAPTURE,
                "Capture file is empty (0 bytes)",
                details = mapOf("file" to cleanName),
            )
        }
        val maxBytes = limits.maxBytes(kind)
        if (sizeBytes > maxBytes) {
            return failure(
                TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
                "Capture size $sizeBytes bytes exceeds limit $maxBytes",
                hint = "Lower quality or shorten the capture",
                details = mapOf(
                    "size_bytes" to sizeBytes.toString(),
                    "max_bytes" to maxBytes.toString(),
                ),
            )
        }
        val normalizedDuration: Long? = when (kind) {
            MediaCaptureKind.PHOTO -> null
            MediaCaptureKind.AUDIO -> {
                if (durationMs == null || durationMs < 0) {
                    return failure(
                        TelephonyErrorCode.INVALID_DURATION,
                        "Audio duration is missing or negative",
                    )
                }
                if (durationMs < limits.minAudioDurationMs) {
                    return failure(
                        TelephonyErrorCode.INVALID_DURATION,
                        "Audio recording is too short (${durationMs} ms; min ${limits.minAudioDurationMs} ms)",
                        details = mapOf(
                            "duration_ms" to durationMs.toString(),
                            "min_ms" to limits.minAudioDurationMs.toString(),
                        ),
                    )
                }
                if (durationMs > limits.maxAudioDurationMs) {
                    return failure(
                        TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
                        "Audio recording is too long (${durationMs} ms; max ${limits.maxAudioDurationMs} ms)",
                        details = mapOf(
                            "duration_ms" to durationMs.toString(),
                            "max_ms" to limits.maxAudioDurationMs.toString(),
                        ),
                    )
                }
                durationMs
            }
        }
        return TelephonyResult.Success(
            CaptureArtifact(
                kind = kind,
                fileName = cleanName,
                sizeBytes = sizeBytes,
                durationMs = normalizedDuration,
            ),
        )
    }

    fun validateRetention(
        existingFiles: Int,
        limits: CaptureLimits = CaptureLimits.Default,
    ): TelephonyResult<Unit> {
        if (existingFiles < 0) {
            return failure(
                TelephonyErrorCode.INVALID_ARGUMENT,
                "existingFiles must be non-negative (got $existingFiles)",
            )
        }
        if (existingFiles >= limits.maxStoredFiles) {
            return failure(
                TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
                "Capture storage limit reached ($existingFiles of ${limits.maxStoredFiles})",
                hint = "Delete old captures before recording a new one",
                details = mapOf(
                    "existing" to existingFiles.toString(),
                    "max" to limits.maxStoredFiles.toString(),
                ),
            )
        }
        return TelephonyResult.Success(Unit)
    }
}

data class CapturePlan(
    val id: String,
    val kind: MediaCaptureKind,
    val fileName: String,
    val outputPath: String,
    val createdAtMillis: Long,
    val maxDurationMs: Long?,
    val limits: CaptureLimits,
)

data class CaptureSession(
    val plan: CapturePlan,
    val startedAtMillis: Long,
)

data class CaptureResult(
    val session: CaptureSession,
    val artifact: CaptureArtifact,
    val elapsedMs: Long,
)

object CaptureFlow {
    private val idRegex = Regex("^[A-Za-z0-9_-]{1,64}$")

    fun plan(
        id: String,
        kind: MediaCaptureKind,
        baseDir: String,
        nowMillis: Long,
        env: CapabilityEnvironment,
        limits: CaptureLimits = CaptureLimits.Default,
        existingFiles: Int = 0,
        requestedDurationMs: Long? = null,
    ): TelephonyResult<CapturePlan> {
        if (!idRegex.matches(id)) {
            return failure(
                TelephonyErrorCode.INVALID_CAPTURE_ID,
                "Capture id must match [A-Za-z0-9_-]{1,64}",
                details = mapOf("id" to id),
            )
        }
        if (nowMillis < 0) {
            return failure(
                TelephonyErrorCode.INVALID_ARGUMENT,
                "Timestamp must be non-negative",
            )
        }
        val status = Capabilities.evaluate(kind.capability, env)
        if (!status.available) {
            return TelephonyResult.Failure(
                status.error ?: TelephonyError(
                    TelephonyErrorCode.CAPABILITY_UNAVAILABLE,
                    "Capture capability ${kind.capability.name} is unavailable",
                ),
            )
        }
        when (val retention = MediaFilePolicy.validateRetention(existingFiles, limits)) {
            is TelephonyResult.Success -> Unit
            is TelephonyResult.Failure -> return retention
        }
        val maxDurationMs: Long? = when (kind) {
            MediaCaptureKind.PHOTO -> {
                if (requestedDurationMs != null) {
                    return failure(
                        TelephonyErrorCode.INVALID_ARGUMENT,
                        "Duration is only supported for audio capture",
                    )
                }
                null
            }
            MediaCaptureKind.AUDIO -> {
                val requested = requestedDurationMs ?: limits.maxAudioDurationMs
                if (requested < limits.minAudioDurationMs ||
                    requested > limits.maxAudioDurationMs
                ) {
                    return failure(
                        TelephonyErrorCode.INVALID_DURATION,
                        "Requested audio duration $requested ms is outside " +
                            "${limits.minAudioDurationMs}..${limits.maxAudioDurationMs} ms",
                        details = mapOf(
                            "requested_ms" to requested.toString(),
                            "min_ms" to limits.minAudioDurationMs.toString(),
                            "max_ms" to limits.maxAudioDurationMs.toString(),
                        ),
                    )
                }
                requested
            }
        }
        val fileName = MediaFilePolicy.newFileName(kind, nowMillis)
        val outputPath = when (
            val resolved = MediaFilePolicy.resolvePath(baseDir, fileName, kind, limits)
        ) {
            is TelephonyResult.Success -> resolved.value
            is TelephonyResult.Failure -> return resolved
        }
        return TelephonyResult.Success(
            CapturePlan(
                id = id,
                kind = kind,
                fileName = fileName,
                outputPath = outputPath,
                createdAtMillis = nowMillis,
                maxDurationMs = maxDurationMs,
                limits = limits,
            ),
        )
    }

    fun start(plan: CapturePlan, nowMillis: Long): TelephonyResult<CaptureSession> {
        if (nowMillis < plan.createdAtMillis) {
            return failure(
                TelephonyErrorCode.INVALID_ARGUMENT,
                "Start time $nowMillis is before plan creation ${plan.createdAtMillis}",
            )
        }
        return TelephonyResult.Success(CaptureSession(plan, nowMillis))
    }

    fun finish(
        session: CaptureSession,
        nowMillis: Long,
        sizeBytes: Long,
    ): TelephonyResult<CaptureResult> {
        val plan = session.plan
        if (nowMillis < session.startedAtMillis) {
            return failure(
                TelephonyErrorCode.INVALID_ARGUMENT,
                "Finish time $nowMillis is before start ${session.startedAtMillis}",
            )
        }
        val elapsed = nowMillis - session.startedAtMillis
        if (plan.kind == MediaCaptureKind.AUDIO &&
            plan.maxDurationMs != null &&
            elapsed > plan.maxDurationMs
        ) {
            return failure(
                TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
                "Recording exceeded planned limit of ${plan.maxDurationMs} ms",
                hint = "Stop recording at or before the planned limit",
                details = mapOf(
                    "elapsed_ms" to elapsed.toString(),
                    "max_ms" to plan.maxDurationMs.toString(),
                ),
            )
        }
        val durationMs = if (plan.kind == MediaCaptureKind.AUDIO) elapsed else null
        val artifact = when (
            val checked = MediaFilePolicy.validateCapture(
                fileName = plan.fileName,
                kind = plan.kind,
                sizeBytes = sizeBytes,
                durationMs = durationMs,
                limits = plan.limits,
            )
        ) {
            is TelephonyResult.Success -> checked.value
            is TelephonyResult.Failure -> return checked
        }
        return TelephonyResult.Success(
            CaptureResult(
                session = session,
                artifact = artifact,
                elapsedMs = elapsed,
            ),
        )
    }

    /** Пора ли принудительно остановить аудиозапись по лимиту плана. */
    fun isExpired(session: CaptureSession, nowMillis: Long): Boolean {
        val max = session.plan.maxDurationMs ?: return false
        return nowMillis - session.startedAtMillis >= max
    }
}

// ---------------------------------------------------------------------------
// Статусы захвата и абстракции бэкендов
// ---------------------------------------------------------------------------

enum class CapturePhase { IDLE, CAPTURING, COMPLETED, FAILED, CANCELLED }

data class CaptureState(
    val phase: CapturePhase = CapturePhase.IDLE,
    val activeKind: MediaCaptureKind? = null,
    val activeId: String? = null,
    val lastArtifact: CaptureArtifact? = null,
    val error: TelephonyError? = null,
) {
    val isBusy: Boolean get() = phase == CapturePhase.CAPTURING

    fun begin(plan: CapturePlan): TelephonyResult<CaptureState> {
        if (isBusy) {
            return failure(
                TelephonyErrorCode.CAPTURE_BUSY,
                "Capture is already in progress",
                hint = "Stop or cancel the active capture first",
                details = mapOf(
                    "active_id" to (activeId ?: ""),
                    "active_kind" to (activeKind?.id ?: ""),
                ),
            )
        }
        return TelephonyResult.Success(
            CaptureState(
                phase = CapturePhase.CAPTURING,
                activeKind = plan.kind,
                activeId = plan.id,
                lastArtifact = lastArtifact,
            ),
        )
    }

    fun complete(
        session: CaptureSession,
        result: CaptureResult,
    ): TelephonyResult<CaptureState> {
        if (!isBusy || activeId != session.plan.id) {
            return failure(
                TelephonyErrorCode.CAPTURE_NOT_ACTIVE,
                "Capture ${session.plan.id} is not active",
            )
        }
        return TelephonyResult.Success(
            CaptureState(
                phase = CapturePhase.COMPLETED,
                lastArtifact = result.artifact,
            ),
        )
    }

    fun markFailed(error: TelephonyError): TelephonyResult<CaptureState> {
        if (!isBusy) {
            return failure(
                TelephonyErrorCode.CAPTURE_NOT_ACTIVE,
                "No active capture to fail",
            )
        }
        return TelephonyResult.Success(
            CaptureState(
                phase = CapturePhase.FAILED,
                lastArtifact = lastArtifact,
                error = error,
            ),
        )
    }

    fun cancel(): TelephonyResult<CaptureState> {
        if (!isBusy) {
            return failure(
                TelephonyErrorCode.CAPTURE_NOT_ACTIVE,
                "No active capture to cancel",
            )
        }
        return TelephonyResult.Success(
            CaptureState(
                phase = CapturePhase.CANCELLED,
                lastArtifact = lastArtifact,
            ),
        )
    }
}

/** Фотосъёмка: реальный бэкенд (CameraX или системный Camera intent) подключается в AgentCore. */
interface PhotoCaptureBackend {
    fun isAvailable(): Boolean
    fun startCapture(plan: CapturePlan): TelephonyResult<Unit>
    fun stopCapture(plan: CapturePlan): TelephonyResult<CaptureArtifact>
    fun cancelCapture()
}

/** Короткая аудиозапись: реальный бэкенд (MediaRecorder) подключается в AgentCore. */
interface AudioCaptureBackend {
    fun isAvailable(): Boolean
    fun startRecording(plan: CapturePlan): TelephonyResult<Unit>
    fun stopRecording(plan: CapturePlan): TelephonyResult<CaptureArtifact>
    fun cancelRecording()
}

// ---------------------------------------------------------------------------
// Android-обвязка (не используется в JVM-тестах)
// ---------------------------------------------------------------------------

object TelephonyMediaTools {
    fun snapshot(context: Context): PermissionSnapshot {
        val declaredNames = declaredPermissions(context)
        val declared = AppPermission.values()
            .filter { it.androidName in declaredNames }
            .toSet()
        val granted = AppPermission.values()
            .filter {
                context.checkSelfPermission(it.androidName) ==
                    PackageManager.PERMISSION_GRANTED
            }
            .toSet()
        return PermissionSnapshot(declared, granted)
    }

    @Suppress("DEPRECATION")
    private fun declaredPermissions(context: Context): Set<String> = try {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        info.requestedPermissions?.toSet() ?: emptySet()
    } catch (_: Exception) {
        emptySet()
    }

    private fun canResolve(context: Context, action: String, uri: String?): Boolean = try {
        val intent = Intent(action).apply {
            if (uri != null) data = Uri.parse(uri)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        intent.resolveActivity(context.packageManager) != null
    } catch (_: Exception) {
        false
    }

    fun environment(
        context: Context,
        snapshot: PermissionSnapshot = snapshot(context),
    ): CapabilityEnvironment {
        val pm = context.packageManager
        val hasSms = canResolve(context, TelephonyIntents.ACTION_SENDTO, "smsto:") ||
            canResolve(context, TelephonyIntents.ACTION_SENDTO, "sms:")
        val hasDial = canResolve(context, TelephonyIntents.ACTION_DIAL, "tel:") ||
            canResolve(context, TelephonyIntents.ACTION_VIEW, "tel:")
        val hasCamera = pm.hasSystemFeature("android.hardware.camera.any")
        val hasMicrophone = pm.hasSystemFeature("android.hardware.microphone")
        return CapabilityEnvironment(
            permissions = snapshot,
            hasSmsHandler = hasSms,
            hasDialHandler = hasDial,
            hasCameraHardware = hasCamera,
            hasMicrophone = hasMicrophone,
        )
    }

    fun capabilities(context: Context): Map<Capability, CapabilityStatus> =
        Capabilities.evaluateAll(environment(context))

    fun capability(context: Context, capability: Capability): CapabilityStatus =
        Capabilities.evaluate(capability, environment(context))

    fun toIntent(spec: IntentSpec): Intent {
        val intent = Intent(spec.action)
        if (spec.dataUri != null) intent.data = Uri.parse(spec.dataUri)
        if (spec.mimeType != null) intent.type = spec.mimeType
        for (category in spec.categories) intent.addCategory(category)
        for ((key, value) in spec.extras) intent.putExtra(key, value)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    fun execute(
        context: Context,
        spec: IntentSpec,
        snapshot: PermissionSnapshot = snapshot(context),
    ): TelephonyResult<Unit> {
        when (val permission = Permissions.checkSpec(snapshot, spec)) {
            is TelephonyResult.Success -> Unit
            is TelephonyResult.Failure -> return permission
        }
        return try {
            val intent = toIntent(spec)
            if (intent.resolveActivity(context.packageManager) == null) {
                return failure(
                    TelephonyErrorCode.NO_HANDLER,
                    "No app can handle ${spec.action} (${spec.label})",
                    hint = "Check <queries> in AndroidManifest or install a handler app",
                )
            }
            context.startActivity(intent)
            TelephonyResult.Success(Unit)
        } catch (e: ActivityNotFoundException) {
            failure(
                TelephonyErrorCode.NO_HANDLER,
                "No app can handle ${spec.label}: ${e.message}",
            )
        } catch (e: SecurityException) {
            failure(
                TelephonyErrorCode.PERMISSION_NOT_GRANTED,
                "SecurityException while starting ${spec.label}: ${e.message}",
            )
        } catch (e: Exception) {
            failure(
                TelephonyErrorCode.INTENT_FAILED,
                "Failed to start ${spec.label}: ${e.message}",
            )
        }
    }

    fun openSmsComposer(
        context: Context,
        number: String,
        text: String,
    ): TelephonyResult<Unit> = when (val spec = TelephonyIntents.smsSend(number, text)) {
        is TelephonyResult.Success -> execute(context, spec.value)
        is TelephonyResult.Failure -> spec
    }

    fun openSmsInbox(context: Context): TelephonyResult<Unit> =
        execute(context, TelephonyIntents.smsViewInbox())

    fun openDialer(context: Context, number: String): TelephonyResult<Unit> =
        when (val spec = TelephonyIntents.dial(number)) {
            is TelephonyResult.Success -> execute(context, spec.value)
            is TelephonyResult.Failure -> spec
        }

    fun openAppPermissionSettings(context: Context): TelephonyResult<Unit> =
        when (val spec = TelephonyIntents.appDetailsSettings(context.packageName)) {
            is TelephonyResult.Success -> execute(context, spec.value)
            is TelephonyResult.Failure -> spec
        }
}
