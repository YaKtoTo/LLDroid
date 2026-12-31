package com.lldroid.agent

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/** Структурированная ошибка инструмента в форме, совместимой с ToolProtocol. */
data class ToolError(
    val code: String,
    val reason: String,
    val hint: String,
    val retryable: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("code", code)
        .put("reason", reason)
        .put("hint", hint)
        .put("retryable", retryable)
}

/**
 * Общая редакция секретов для уведомлений и истории буфера обмена.
 * OTP/коды подтверждения/пароли/токены не должны попадать в буфер и логи.
 */
object SecretRedactor {
    const val MARKER = "[redacted]"

    private const val LEFT = "(?<![\\p{L}\\p{N}_])"
    private const val RIGHT = "(?![\\p{L}\\p{N}_])"
    private const val VALUE = "(?!\\[redacted\\])([^\\s,;]+)"
    private const val VALUE_WITH_DIGIT = "(?!\\[redacted\\])([^\\s,;]*\\d[^\\s,;]*)"

    private const val STRONG_LABELS =
        "password|passwd|pwd|passphrase|пароль|пароля|паролю|паролем|" +
            "пин(?:-?код)?|pin|otp|2fa(?:\\s+code)?|two[- ]factor(?:\\s+code)?|" +
            "passcode|one[- ]time(?:\\s+(?:password|code))?|" +
            "verification\\s+code|confirmation\\s+code|auth(?:entication)?\\s+code|" +
            "sms\\s+code|security\\s+code|код\\s+подтверждения|код\\s+из\\s+смс|" +
            "одноразовый\\s+код|код\\s+доступа"

    private val STRONG_DELIMITED = Regex(
        "(?iu)$LEFT($STRONG_LABELS)$RIGHT(\\s*(?:is|это|[:=—–-])\\s*)($VALUE)",
    )
    private val STRONG_SPACE_DIGIT = Regex(
        "(?iu)$LEFT($STRONG_LABELS)$RIGHT\\s+($VALUE_WITH_DIGIT)",
    )
    private val WEAK_DELIMITED = Regex(
        "(?iu)$LEFT(code|код)$RIGHT(\\s*(?:is|это|[:=—–-])\\s*)($VALUE_WITH_DIGIT)",
    )
    private val WEAK_SPACE_DIGIT = Regex(
        "(?iu)$LEFT(code|код)$RIGHT\\s+($VALUE_WITH_DIGIT)",
    )
    private val REVERSE_CODE = Regex(
        "(?iu)$LEFT(?=[A-Za-z0-9]*\\d)([A-Za-z0-9]{4,8})(?:\\s*[—–-]\\s*|\\s+)" +
            "(?:(?:is|это)\\s+)?(?:(?:your|ваш[ае]?)\\s+)?" +
            "(?:(?:verification|confirmation|auth(?:entication)?|sms|security|one[- ]time)\\s+)?" +
            "(?:code|код)(?:\\s+подтверждения)?$RIGHT",
    )
    private val BEARER = Regex("(?iu)$LEFT(bearer)[ \\t]+([A-Za-z0-9._~+/=-]{10,})")
    private val LABELED_TOKEN = Regex(
        "(?iu)$LEFT(token|access[\\s_-]?token|refresh[\\s_-]?token|" +
            "api[\\s_-]?key|apikey|secret[\\s_-]?key)$RIGHT(\\s*[:=]\\s*)($VALUE)",
    )
    private val KEY_PREFIXES = listOf(
        Regex("(?i)$LEFT(?:sk|pk|rk)-[A-Za-z0-9_-]{12,}"),
        Regex("(?i)ghp_[A-Za-z0-9]{20,}"),
        Regex("(?i)AIza[0-9A-Za-z_-]{20,}"),
    )
    private val SENSITIVE_CONTEXT = Regex(
        "(?iu)$LEFT(?:otp|2fa|two[- ]factor|verification\\s+code|confirmation\\s+code|" +
            "auth(?:entication)?\\s+code|sms\\s+code|security\\s+code|passcode|" +
            "one[- ]time\\s+(?:code|password)|код\\s+подтверждения|код\\s+из\\s+смс|" +
            "одноразовый\\s+код|код\\s+доступа|пароль|пароля|password|passwd)$RIGHT",
    )
    private val NUMERIC_CODE = Regex(
        "(?<![\\p{L}\\p{N}])\\d(?:[\\s-]?\\d){3,7}(?![\\p{L}\\p{N}])",
    )

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = text

        out = STRONG_DELIMITED.replace(out) { m ->
            m.groupValues[1] + m.groupValues[2] + MARKER
        }
        out = STRONG_SPACE_DIGIT.replace(out) { m ->
            m.groupValues[1] + " " + MARKER
        }
        out = WEAK_DELIMITED.replace(out) { m ->
            m.groupValues[1] + m.groupValues[2] + MARKER
        }
        out = WEAK_SPACE_DIGIT.replace(out) { m ->
            m.groupValues[1] + " " + MARKER
        }
        out = REVERSE_CODE.replace(out) { MARKER }
        out = BEARER.replace(out) { m -> m.groupValues[1] + " " + MARKER }
        out = LABELED_TOKEN.replace(out) { m ->
            m.groupValues[1] + m.groupValues[2] + MARKER
        }
        for (pattern in KEY_PREFIXES) {
            out = pattern.replace(out) { MARKER }
        }
        if (SENSITIVE_CONTEXT.containsMatchIn(out)) {
            out = NUMERIC_CODE.replace(out) { MARKER }
        }
        return out
    }

    fun containsSecret(text: String): Boolean = redact(text) != text
}

data class NotificationAction(
    val index: Int,
    val title: String,
    val reply: Boolean = false,
)

data class AgentNotification(
    val key: String,
    val packageName: String,
    val title: String = "",
    val text: String = "",
    val time: Long = 0L,
    val ongoing: Boolean = false,
    val canOpen: Boolean = false,
    val canReply: Boolean = false,
    val replyActionIndex: Int = -1,
    val actions: List<NotificationAction> = emptyList(),
    val redacted: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", key)
        .put("package", packageName)
        .put("title", title)
        .put("text", text)
        .put("time", time)
        .put("ongoing", ongoing)
        .put("can_open", canOpen)
        .put("can_reply", canReply)
        .put("reply_action_index", replyActionIndex)
        .put("redacted", redacted)
        .put(
            "actions",
            JSONArray().apply {
                actions.forEach { action ->
                    put(
                        JSONObject()
                            .put("index", action.index)
                            .put("title", action.title)
                            .put("reply", action.reply),
                    )
                }
            },
        )
}

/** Редакция и обрезка полей уведомления до попадания в буфер. */
object NotificationSanitizer {
    fun sanitize(
        item: AgentNotification,
        maxTitleLength: Int = 200,
        maxTextLength: Int = 4000,
    ): AgentNotification {
        val redactedTitle = SecretRedactor.redact(item.title)
        val redactedText = SecretRedactor.redact(item.text)
        val actions = item.actions.map { action ->
            action.copy(title = SecretRedactor.redact(action.title).take(120))
        }
        val actionsRedacted = actions.indices.any { actions[it].title != item.actions[it].title.take(120) }
        return item.copy(
            title = redactedTitle.take(maxTitleLength),
            text = redactedText.take(maxTextLength),
            actions = actions,
            redacted = item.redacted ||
                redactedTitle != item.title ||
                redactedText != item.text ||
                actionsRedacted,
        )
    }
}

/**
 * Кольцевой буфер уведомлений: фиксированная ёмкость, замена по key,
 * лимиты на длину title/text, редакция секретов при добавлении.
 */
class NotificationBuffer(
    val capacity: Int = 50,
    val maxTitleLength: Int = 200,
    val maxTextLength: Int = 4000,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
        require(maxTitleLength > 0) { "maxTitleLength must be positive" }
        require(maxTextLength > 0) { "maxTextLength must be positive" }
    }

    private val items = ArrayDeque<AgentNotification>()
    private val lock = Any()

    /** Добавляет уведомление (в конец, самое свежее) и возвращает сохранённую версию. */
    fun add(raw: AgentNotification): AgentNotification = synchronized(lock) {
        val sanitized = NotificationSanitizer.sanitize(raw, maxTitleLength, maxTextLength)
        val existing = items.indexOfFirst { it.key == sanitized.key }
        if (existing >= 0) items.removeAt(existing)
        items.addLast(sanitized)
        while (items.size > capacity) items.removeFirst()
        sanitized
    }

    fun remove(key: String): Boolean = synchronized(lock) {
        val index = items.indexOfFirst { it.key == key }
        if (index < 0) {
            false
        } else {
            items.removeAt(index)
            true
        }
    }

    fun get(key: String): AgentNotification? = synchronized(lock) {
        items.firstOrNull { it.key == key }
    }

    fun listNewestFirst(): List<AgentNotification> = synchronized(lock) {
        items.reversed()
    }

    fun clear(): Unit = synchronized(lock) { items.clear() }

    fun size(): Int = synchronized(lock) { items.size }
}

interface NotificationOps {
    fun permissionGranted(): Boolean
    fun open(key: String): Boolean
    fun reply(key: String, replyActionIndex: Int, text: String): Boolean
    fun dismiss(key: String): Boolean
}

sealed class NotificationToolResult {
    abstract fun toJson(): String

    data class Ok(
        val notifications: List<AgentNotification> = emptyList(),
        val notification: AgentNotification? = null,
        val message: String = "OK",
    ) : NotificationToolResult() {
        override fun toJson(): String = JSONObject()
            .put("ok", true)
            .put("message", message)
            .put(
                "notifications",
                JSONArray().apply { notifications.forEach { put(it.toJson()) } },
            )
            .apply {
                if (notification != null) put("notification", notification.toJson())
            }
            .toString()
    }

    data class Error(val error: ToolError) : NotificationToolResult() {
        override fun toJson(): String = JSONObject()
            .put("ok", false)
            .put("error", error.toJson())
            .toString()
    }
}

/** Чистое ядро инструментов уведомлений: list/open/reply/dismiss и ошибки доступа. */
class NotificationTools(
    private val ops: NotificationOps,
    val buffer: NotificationBuffer = NotificationBuffer(),
) {
    companion object {
        const val ERR_PERMISSION_DENIED = "PERMISSION_DENIED"
        const val ERR_NOT_FOUND = "NOT_FOUND"
        const val ERR_INVALID_PARAMS = "INVALID_PARAMS"
        const val ERR_REPLY_NOT_SUPPORTED = "REPLY_NOT_SUPPORTED"
        const val ERR_REPLY_EMPTY = "REPLY_EMPTY"
        const val ERR_OPEN_NOT_SUPPORTED = "OPEN_NOT_SUPPORTED"
        const val ERR_ACTION_FAILED = "ACTION_FAILED"

        const val MAX_LIST_LIMIT = 100
        const val MAX_REPLY_LENGTH = 2000
    }

    fun onPosted(notification: AgentNotification): AgentNotification = buffer.add(notification)

    fun onRemoved(key: String): Boolean = buffer.remove(key)

    fun list(
        packageName: String? = null,
        query: String? = null,
        ongoing: Boolean? = null,
        limit: Int = 20,
    ): NotificationToolResult {
        if (!hasPermission()) return permissionDenied()
        if (limit !in 1..MAX_LIST_LIMIT) {
            return failure(
                ERR_INVALID_PARAMS,
                "limit must be in 1..$MAX_LIST_LIMIT, got $limit.",
                "Pass a limit between 1 and $MAX_LIST_LIMIT.",
            )
        }
        val pkg = packageName?.trim().orEmpty()
        val q = query?.trim().orEmpty()
        val result = buffer.listNewestFirst().asSequence()
            .filter { pkg.isEmpty() || it.packageName == pkg }
            .filter { ongoing == null || it.ongoing == ongoing }
            .filter { item ->
                q.isEmpty() ||
                    item.title.contains(q, ignoreCase = true) ||
                    item.text.contains(q, ignoreCase = true) ||
                    item.packageName.contains(q, ignoreCase = true) ||
                    item.actions.any { it.title.contains(q, ignoreCase = true) }
            }
            .take(limit)
            .toList()
        return NotificationToolResult.Ok(
            notifications = result,
            message = "Found ${result.size} notification(s).",
        )
    }

    fun open(key: String): NotificationToolResult {
        if (!hasPermission()) return permissionDenied()
        val id = key.trim()
        if (id.isEmpty()) {
            return failure(ERR_INVALID_PARAMS, "Notification key is empty.", "Pass key from notification_list.")
        }
        val item = buffer.get(id) ?: return notFound(id)
        if (!item.canOpen) {
            return failure(
                ERR_OPEN_NOT_SUPPORTED,
                "Notification '$id' has no open/content action.",
                "Try reply or dismiss, or ask the user to open the app manually.",
            )
        }
        val ok = safely { ops.open(id) }
        if (!ok) {
            return actionFailed("open", id)
        }
        return NotificationToolResult.Ok(
            notification = item,
            message = "Opened notification from ${item.packageName}.",
        )
    }

    fun reply(key: String, text: String): NotificationToolResult {
        if (!hasPermission()) return permissionDenied()
        val id = key.trim()
        if (id.isEmpty()) {
            return failure(ERR_INVALID_PARAMS, "Notification key is empty.", "Pass key from notification_list.")
        }
        val item = buffer.get(id) ?: return notFound(id)
        val message = text.replace("\r\n", "\n").trim()
        if (message.isEmpty()) {
            return failure(
                ERR_REPLY_EMPTY,
                "Reply text is empty.",
                "Pass non-empty text in params.text.",
            )
        }
        if (message.length > MAX_REPLY_LENGTH) {
            return failure(
                ERR_INVALID_PARAMS,
                "Reply text is too long (${message.length} chars, max $MAX_REPLY_LENGTH).",
                "Shorten the reply text.",
            )
        }
        if (!item.canReply || item.replyActionIndex < 0) {
            return failure(
                ERR_REPLY_NOT_SUPPORTED,
                "Notification '$id' has no reply action with remote input.",
                "Use notification_open instead, or dismiss it.",
            )
        }
        val ok = safely { ops.reply(id, item.replyActionIndex, message) }
        if (!ok) {
            return actionFailed("reply", id)
        }
        return NotificationToolResult.Ok(
            notification = item,
            message = "Replied to notification from ${item.packageName}.",
        )
    }

    fun dismiss(key: String): NotificationToolResult {
        if (!hasPermission()) return permissionDenied()
        val id = key.trim()
        if (id.isEmpty()) {
            return failure(ERR_INVALID_PARAMS, "Notification key is empty.", "Pass key from notification_list.")
        }
        val item = buffer.get(id) ?: return notFound(id)
        val ok = safely { ops.dismiss(id) }
        if (!ok) {
            return actionFailed("dismiss", id)
        }
        buffer.remove(id)
        return NotificationToolResult.Ok(
            notification = item,
            message = "Dismissed notification from ${item.packageName}.",
        )
    }

    /** JSON-точка входа для AgentCore: notification_list/open/reply/dismiss. */
    fun execute(action: String, params: JSONObject = JSONObject()): String {
        val result = when (action.trim().lowercase()) {
            "notification_list", "notifications_list", "notifications_recent", "list" -> list(
                packageName = params.optString("package").takeIf { it.isNotBlank() },
                query = params.optString("query").ifBlank { params.optString("text") }
                    .takeIf { it.isNotBlank() },
                ongoing = if (params.has("ongoing") && !params.isNull("ongoing")) {
                    params.optBoolean("ongoing")
                } else {
                    null
                },
                limit = if (params.has("limit")) params.optInt("limit", 20) else 20,
            )
            "notification_open", "open" -> open(params.optString("key"))
            "notification_reply", "reply" -> reply(params.optString("key"), params.optString("text"))
            "notification_dismiss", "dismiss" -> dismiss(params.optString("key"))
            else -> NotificationToolResult.Error(
                ToolError(
                    ERR_INVALID_PARAMS,
                    "Unknown notification action '$action'.",
                    "Use notification_list, notification_open, notification_reply or notification_dismiss.",
                ),
            )
        }
        return result.toJson()
    }

    private fun hasPermission(): Boolean = safely { ops.permissionGranted() }

    private fun permissionDenied(): NotificationToolResult.Error = failure(
        ERR_PERMISSION_DENIED,
        "Notification listener access is not granted or the service is not connected.",
        "Enable notification access for LLDroid in system settings, then retry.",
    )

    private fun notFound(key: String): NotificationToolResult.Error = failure(
        ERR_NOT_FOUND,
        "Notification '$key' is not in the buffer.",
        "Call notification_list to refresh keys; the notification may have been dismissed.",
    )

    private fun actionFailed(action: String, key: String): NotificationToolResult.Error = failure(
        ERR_ACTION_FAILED,
        "Platform rejected notification $action for '$key'.",
        "The notification may have changed or disappeared; retry after notification_list.",
        retryable = true,
    )

    private fun failure(
        code: String,
        reason: String,
        hint: String,
        retryable: Boolean = false,
    ): NotificationToolResult.Error = NotificationToolResult.Error(
        ToolError(code, reason, hint.trimStart(), retryable),
    )

    private inline fun safely(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: Exception) {
        false
    }
}

/**
 * Сервис доступа к уведомлениям. Файл создаётся без правки AndroidManifest:
 * для включения нужно добавить <service> с BIND_NOTIFICATION_LISTENER_SERVICE
 * и разрешением пользователя в настройках доступа к уведомлениям.
 */
class LldroidNotificationListenerService : NotificationListenerService() {
    @Volatile
    private var connected: Boolean = false

    private val ops = object : NotificationOps {
        override fun permissionGranted(): Boolean =
            connected && instance === this@LldroidNotificationListenerService

        override fun open(key: String): Boolean = runCatching {
            val sbn = findActive(key) ?: return false
            val pending = sbn.notification.contentIntent ?: return false
            pending.send()
            true
        }.getOrDefault(false)

        override fun reply(key: String, replyActionIndex: Int, text: String): Boolean =
            runCatching {
                val sbn = findActive(key) ?: return false
                val action = sbn.notification.actions?.getOrNull(replyActionIndex) ?: return false
                val inputs = action.remoteInputs ?: return false
                if (inputs.isEmpty()) return false
                val intent = Intent()
                val results = Bundle()
                for (input in inputs) {
                    val resultKey = input.resultKey ?: continue
                    results.putCharSequence(resultKey, text)
                }
                RemoteInput.addResultsToIntent(inputs, intent, results)
                val pending = action.actionIntent ?: return false
                pending.send(this@LldroidNotificationListenerService, 0, intent)
                true
            }.getOrDefault(false)

        override fun dismiss(key: String): Boolean = runCatching {
            cancelNotification(key)
            true
        }.getOrDefault(false)
    }

    private var tools: NotificationTools? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        instance = this
        val core = tools ?: NotificationTools(ops).also { tools = it }
        syncActiveNotifications(core)
    }

    override fun onListenerDisconnected() {
        connected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == null) return
        val core = tools ?: NotificationTools(ops).also { tools = it }
        core.onPosted(toModel(sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        tools?.onRemoved(notificationKey(sbn))
    }

    override fun onDestroy() {
        connected = false
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun syncActiveNotifications(core: NotificationTools) {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in active) {
            if (sbn != null) core.onPosted(toModel(sbn))
        }
    }

    private fun findActive(key: String): StatusBarNotification? =
        runCatching { activeNotifications }
            .getOrNull()
            ?.firstOrNull { it != null && notificationKey(it) == key }

    private fun notificationKey(sbn: StatusBarNotification): String {
        val existing = sbn.key
        if (!existing.isNullOrBlank()) return existing
        return "${sbn.packageName}:${sbn.id}:${sbn.tag.orEmpty()}"
    }

    private fun toModel(sbn: StatusBarNotification): AgentNotification {
        val notification = sbn.notification
        val extras = notification.extras
        val title = (
            extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
                ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            )?.toString().orEmpty()

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString() }
            ?.filter { it.isNotBlank() }
            ?.joinToString("\n")
        val text = listOf(bigText, plainText, summaryText)
            .firstOrNull { !it.isNullOrBlank() }
            ?: lines.orEmpty()

        val rawActions = notification.actions
        val actions = rawActions?.mapIndexed { index, action ->
            val hasReply = action.remoteInputs?.isNotEmpty() == true
            NotificationAction(
                index = index,
                title = action.title?.toString().orEmpty(),
                reply = hasReply,
            )
        }.orEmpty()
        val replyIndex = actions.firstOrNull { it.reply }?.index ?: -1
        val flags = notification.flags
        val ongoing = (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0

        return AgentNotification(
            key = notificationKey(sbn),
            packageName = sbn.packageName.orEmpty(),
            title = title,
            text = text,
            time = sbn.postTime,
            ongoing = ongoing,
            canOpen = notification.contentIntent != null,
            canReply = replyIndex >= 0,
            replyActionIndex = replyIndex,
            actions = actions,
        )
    }

    companion object {
        @Volatile
        var instance: LldroidNotificationListenerService? = null
            private set

        fun isConnected(): Boolean = instance?.connected == true

        fun currentTools(): NotificationTools? = instance?.tools

        /** Проверка, что LLDroid включён в «Доступ к уведомлениям». */
        fun isPermissionGranted(context: Context): Boolean {
            val flattened = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ) ?: return false
            val expected = ComponentName(context, LldroidNotificationListenerService::class.java)
            return flattened.split(':').any { entry ->
                val component = ComponentName.unflattenFromString(entry) ?: return@any false
                component.packageName == expected.packageName &&
                    component.className == expected.className
            }
        }

        fun accessSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
