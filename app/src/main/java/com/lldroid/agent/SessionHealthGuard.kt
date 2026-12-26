package com.lldroid.agent

import org.json.JSONObject

enum class SessionHealthState {
    /** Сервис привязан, действия разрешены. */
    CONNECTED,

    /** Связь потеряна, но идёт grace-период (по умолчанию 3 с). */
    RECONNECTING,

    /** Grace истёк или служба никогда не была подключена — run надо завершать. */
    DISCONNECTED,
}

enum class HealthFailureKind(val code: String?) {
    NONE(null),
    SERVICE_LOST("service_lost"),
    INJECT_EVENTS_DENIED("inject_events_denied"),
}

data class SessionHealthStatus(
    val state: SessionHealthState,
    /** Сервис доступен прямо сейчас. */
    val connected: Boolean,
    /** Можно выполнять действия Accessibility. */
    val canAct: Boolean,
    /** Run должен честно завершиться ошибкой accessibility_not_connected. */
    val shouldAbortRun: Boolean,
    /** Имеет смысл подождать/повторить (идёт grace-период). */
    val retryable: Boolean,
    /** Поколение сессии: растёт на каждом разрыве/переподключении. */
    val epoch: Long,
    /** "accessibility_not_connected" или null, если служба подключена. */
    val errorCode: String?,
    /** Причина сбоя: service_lost / inject_events_denied. */
    val reasonCode: String?,
    /** Человеческий текст для пользователя (русский). */
    val userMessage: String?,
    val oemHint: OemHint,
    val steps: List<String>,
    val actions: List<HealthAction>,
    val graceRemainingMs: Long,
    val retryAfterMs: Long?,
    /** Техническая деталь исключения/сообщения, если была. */
    val detail: String?,
)

/**
 * Чистая Kotlin-машина состояния здоровья Accessibility/ввода.
 *
 * - Grace-период: потеря службы переводит в RECONNECTING на [graceMs];
 *   повторное переподключение успевает спасти run, истечение grace даёт
 *   честную ошибку accessibility_not_connected.
 * - Эпохи: [epoch] увеличивается на каждом переходе (подключение, потеря,
 *   истечение grace). [captureEpoch] + [isEpochCurrent] отбрасывают старые
 *   батчи/события после разрыва — «догоняющего» replay нет.
 * - Детект SecurityException/INJECT_EVENTS: [recordException] /
 *   [recordFailureMessage] сразу переводят в DISCONNECTED с OEM-подсказкой.
 *
 * Время инжектируется через [clock] (миллисекунды, монотонные), поэтому
 * машина полностью тестируется на JVM без Android.
 */
class SessionHealthGuard(
    private val graceMs: Long = DEFAULT_GRACE_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    device: DeviceProfile = DeviceProfile.GENERIC,
) {
    private val lock = Any()
    private val graceMsSafe = graceMs.coerceAtLeast(0L)
    private val oemHint: OemHint = OemHints.detect(device)

    private var state: SessionHealthState = SessionHealthState.DISCONNECTED
    private var epoch: Long = 0L
    private var failureKind: HealthFailureKind = HealthFailureKind.SERVICE_LOST
    private var failureDetail: String? = null
    private var graceDeadlineMs: Long? = null

    /** Подсказка прошивки, определённая по [device]. */
    val hint: OemHint get() = oemHint

    fun onServiceConnected(): SessionHealthStatus = synchronized(lock) {
        val now = clock()
        evaluateLocked(now)
        if (state != SessionHealthState.CONNECTED) {
            state = SessionHealthState.CONNECTED
            epoch++
            failureKind = HealthFailureKind.NONE
            failureDetail = null
            graceDeadlineMs = null
        }
        statusLocked(now)
    }

    fun onAccessibilityLost(reason: String = REASON_SERVICE_LOST): SessionHealthStatus =
        synchronized(lock) {
            val now = clock()
            evaluateLocked(now)
            when (state) {
                SessionHealthState.CONNECTED -> {
                    state = SessionHealthState.RECONNECTING
                    epoch++
                    failureKind = HealthFailureKind.SERVICE_LOST
                    failureDetail = reason
                    graceDeadlineMs = now + graceMsSafe
                }
                SessionHealthState.RECONNECTING -> {
                    // Повторный сигнал не продлевает grace-период.
                    if (failureDetail == null) failureDetail = reason
                }
                SessionHealthState.DISCONNECTED -> {
                    if (failureKind == HealthFailureKind.NONE) {
                        failureKind = HealthFailureKind.SERVICE_LOST
                    }
                    if (failureDetail == null) failureDetail = reason
                }
            }
            statusLocked(now)
        }

    /** Система отклонила ввод (SecurityException / INJECT_EVENTS). Без grace. */
    fun onInjectionDenied(detail: String? = null): SessionHealthStatus = synchronized(lock) {
        val now = clock()
        evaluateLocked(now)
        if (state != SessionHealthState.DISCONNECTED ||
            failureKind != HealthFailureKind.INJECT_EVENTS_DENIED
        ) {
            if (state != SessionHealthState.DISCONNECTED) epoch++
            state = SessionHealthState.DISCONNECTED
            failureKind = HealthFailureKind.INJECT_EVENTS_DENIED
            failureDetail = detail
            graceDeadlineMs = null
        } else if (detail != null) {
            failureDetail = detail
        }
        statusLocked(now)
    }

    /**
     * Сверка с фактическим наличием сервиса. Удобно вызывать перед действием:
     * сервис пропал — стартует grace; появился снова — переподключение.
     */
    fun refresh(serviceAvailable: Boolean): SessionHealthStatus = synchronized(lock) {
        val now = clock()
        evaluateLocked(now)
        if (serviceAvailable) {
            if (state != SessionHealthState.CONNECTED) {
                state = SessionHealthState.CONNECTED
                epoch++
                failureKind = HealthFailureKind.NONE
                failureDetail = null
                graceDeadlineMs = null
            }
        } else if (state == SessionHealthState.CONNECTED) {
            state = SessionHealthState.RECONNECTING
            epoch++
            failureKind = HealthFailureKind.SERVICE_LOST
            failureDetail = REASON_SERVICE_LOST
            graceDeadlineMs = now + graceMsSafe
        }
        statusLocked(now)
    }

    fun status(): SessionHealthStatus = synchronized(lock) {
        val now = clock()
        statusLocked(now)
    }

    /** Захватить эпоху для батча/ожидания события; null — служба не готова. */
    fun captureEpoch(): Long? = synchronized(lock) {
        val now = clock()
        evaluateLocked(now)
        if (state == SessionHealthState.CONNECTED) epoch else null
    }

    /** Годен ли батч/событие с эпохой [candidate]? Старые эпохи отбрасываются. */
    fun isEpochCurrent(candidate: Long): Boolean = synchronized(lock) {
        val now = clock()
        evaluateLocked(now)
        state == SessionHealthState.CONNECTED && candidate == epoch
    }

    /** Синоним для фильтра входящих событий: доставить только актуальные. */
    fun acceptEvent(eventEpoch: Long): Boolean = isEpochCurrent(eventEpoch)

    fun isConnected(): Boolean = status().connected

    fun canAct(): Boolean = status().canAct

    fun shouldAbortRun(): Boolean = status().shouldAbortRun

    fun graceRemainingMs(): Long = status().graceRemainingMs

    /** Классифицирует исключение; если это потеря прав ввода — фиксирует сбой. */
    fun recordException(error: Throwable?): SessionHealthStatus? {
        val detail = classifyThrowable(error) ?: return null
        return onInjectionDenied(detail)
    }

    /** Текстовая проверка ошибки (например, из dispatchGesture/лога). */
    fun recordFailureMessage(
        message: String?,
        isSecurityException: Boolean = false,
    ): SessionHealthStatus? {
        val detail = classifyFailureMessage(message, isSecurityException) ?: return null
        return onInjectionDenied(detail)
    }

    /**
     * Структурированная ошибка для LLM/UI в формате ToolProtocol.
     * null — служба здорова.
     */
    fun toolErrorJson(): JSONObject? {
        val s = status()
        if (s.connected) return null
        val reason = when (s.reasonCode) {
            HealthFailureKind.INJECT_EVENTS_DENIED.code ->
                "Accessibility input was denied (INJECT_EVENTS); the LLDroid " +
                    "accessibility service is not connected or lost permission."
            else -> "Accessibility service is not connected ($ERROR_ACCESSIBILITY_NOT_CONNECTED)."
        }
        val hint = when (s.state) {
            SessionHealthState.RECONNECTING ->
                "Accessibility service is reconnecting; retry after ${s.graceRemainingMs} ms " +
                    "(grace period), do not start new actions yet."
            SessionHealthState.DISCONNECTED -> "${s.oemHint.toolHint} Then retry."
            SessionHealthState.CONNECTED -> ""
        }
        return ToolProtocol.errorJson(
            code = ERROR_ACCESSIBILITY_NOT_CONNECTED,
            reason = reason,
            hint = hint,
            retryable = s.retryable,
        )
    }

    fun toolErrorMessage(): String = toolErrorJson()?.toString().orEmpty()

    private fun evaluateLocked(now: Long) {
        if (state != SessionHealthState.RECONNECTING) return
        val deadline = graceDeadlineMs ?: return
        if (now >= deadline) {
            state = SessionHealthState.DISCONNECTED
            epoch++
            graceDeadlineMs = null
        }
    }

    private fun statusLocked(now: Long): SessionHealthStatus {
        evaluateLocked(now)
        val connected = state == SessionHealthState.CONNECTED
        val remaining = if (state == SessionHealthState.RECONNECTING && graceDeadlineMs != null) {
            (graceDeadlineMs!! - now).coerceAtLeast(0L)
        } else {
            0L
        }
        val message = when (state) {
            SessionHealthState.CONNECTED -> null
            SessionHealthState.RECONNECTING ->
                "Служба специальных возможностей LLDroid временно недоступна — " +
                    "переподключаемся…"
            SessionHealthState.DISCONNECTED -> if (
                failureKind == HealthFailureKind.INJECT_EVENTS_DENIED
            ) {
                "Система отклонила ввод через специальные возможности (INJECT_EVENTS). " +
                    "Служба LLDroid не подключена или потеряла разрешение.\n\n" +
                    oemHint.message
            } else {
                "Служба специальных возможностей LLDroid не подключена " +
                    "($ERROR_ACCESSIBILITY_NOT_CONNECTED).\n\n" + oemHint.message
            }
        }
        return SessionHealthStatus(
            state = state,
            connected = connected,
            canAct = connected,
            shouldAbortRun = state == SessionHealthState.DISCONNECTED,
            retryable = state == SessionHealthState.RECONNECTING,
            epoch = epoch,
            errorCode = if (connected) null else ERROR_ACCESSIBILITY_NOT_CONNECTED,
            reasonCode = if (connected) null else failureKind.code,
            userMessage = message,
            oemHint = oemHint,
            steps = if (connected) emptyList() else oemHint.steps,
            actions = if (connected) emptyList() else oemHint.actions,
            graceRemainingMs = remaining,
            retryAfterMs = if (state == SessionHealthState.RECONNECTING) remaining else null,
            detail = if (connected) null else failureDetail,
        )
    }

    companion object {
        const val DEFAULT_GRACE_MS = 3_000L
        const val ERROR_ACCESSIBILITY_NOT_CONNECTED = "accessibility_not_connected"
        const val REASON_SERVICE_LOST = "service_lost"
        const val REASON_INJECT_EVENTS_DENIED = "inject_events_denied"

        /** Найти деталь ошибки в цепочке исключений; null — не про Accessibility/ввод. */
        fun classifyThrowable(error: Throwable?): String? {
            if (error == null) return null
            val chain = generateSequence(error) { it.cause }.take(8).toList()
            val text = chain.mapNotNull { it.message }.joinToString(" | ")
            val security = chain.any {
                it is SecurityException || it.javaClass.simpleName.contains("SecurityException")
            }
            val matched = classifyFailureMessage(text, security) ?: return null
            val className = error.javaClass.simpleName
            return if (text.isBlank()) className else "$className: $matched".take(400)
        }

        /**
         * Чистая проверка текста ошибки: SecurityException, INJECT_EVENTS,
         * отказ инъекции ввода, потеря привязки Accessibility.
         */
        fun classifyFailureMessage(
            message: String?,
            isSecurityException: Boolean = false,
        ): String? {
            val text = message?.trim().orEmpty()
            val lower = text.lowercase()
            val inject = lower.contains("inject_events") ||
                lower.contains("inject events") ||
                lower.contains("not allowed to inject") ||
                lower.contains("injecting events") ||
                lower.contains("msecuritymanagerservice")
            val accessibilityLost = lower.contains("accessibility") && (
                lower.contains("not connected") ||
                    lower.contains("not enabled") ||
                    lower.contains("not bound") ||
                    lower.contains("disabled") ||
                    lower.contains("not running") ||
                    (lower.contains("permission") &&
                        (lower.contains("denied") || lower.contains("not granted")))
                )
            val permissionDenied = (lower.contains("permission denial") ||
                lower.contains("permission denied") ||
                lower.contains("not allowed")) &&
                (lower.contains("gesture") ||
                    lower.contains("input") ||
                    lower.contains("window"))
            if (!isSecurityException && !inject && !accessibilityLost && !permissionDenied) {
                return null
            }
            return when {
                text.isNotEmpty() -> text.take(400)
                isSecurityException -> "SecurityException"
                else -> "injection denied"
            }
        }
    }
}
