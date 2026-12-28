package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Сабагенты — дочерние сессии агента.
 *
 * Модуль не зависит от Android и AgentCore: оркестратор получает через
 * конструктор [SubagentRunner] (шаг LLM/агентного цикла) и
 * [SubagentToolExecutor] (исполнение инструмента). Интеграция с AgentCore
 * заключается в реализации этих двух интерфейсов поверх существующего цикла
 * и ActionExecutor.
 *
 * Возможности:
 * - модель дочерней сессии (id, задача, роль, override провайдера/модели,
 *   разрешённые инструменты, лимиты шагов и времени, статус);
 * - spawn / run / cancel, параллельные дочерние сессии, лимит параллелизма;
 * - лимит шагов (STEP_LIMIT) и времени (TIMED_OUT / TIME_LIMIT) без
 *   зависания вызывающего потока;
 * - запрет рекурсии (maxDepth) и дедлоков (запуск предка/себя из сабагента);
 * - structured-ошибки, сбор шагов и результата, передача результата родителю;
 * - JSON-сериализация шагов, результата и ошибок.
 */

// ---------------------------------------------------------------------------
// Модель данных
// ---------------------------------------------------------------------------

/** Structured-ошибка сабагента. */
data class SubagentError(
    val code: String,
    val reason: String,
    val hint: String = "",
    val retryable: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("code", code)
        .put("reason", reason)
        .put("hint", hint)
        .put("retryable", retryable)

    fun toJsonString(): String = toJson().toString()

    companion object {
        fun fromJson(o: JSONObject): SubagentError = SubagentError(
            code = o.optString("code", "UNKNOWN"),
            reason = o.optString("reason", ""),
            hint = o.optString("hint", ""),
            retryable = o.optBoolean("retryable", false),
        )
    }
}

/** Коды structured-ошибок сабагентов. */
object SubagentErrorCodes {
    const val INVALID_TASK = "INVALID_TASK"
    const val INVALID_ROLE = "INVALID_ROLE"
    const val INVALID_LIMITS = "INVALID_LIMITS"
    const val RECURSION_FORBIDDEN = "RECURSION_FORBIDDEN"
    const val DEADLOCK_FORBIDDEN = "DEADLOCK_FORBIDDEN"
    const val INVALID_PARENT = "INVALID_PARENT"
    const val MAX_PARALLEL = "MAX_PARALLEL"
    const val UNKNOWN_SESSION = "UNKNOWN_SESSION"
    const val STEP_LIMIT = "STEP_LIMIT"
    const val TIME_LIMIT = "TIME_LIMIT"
    const val CANCELLED = "CANCELLED"
    const val TOOL_NOT_ALLOWED = "TOOL_NOT_ALLOWED"
    const val INVALID_TOOL = "INVALID_TOOL"
    const val TOOL_FAILED = "TOOL_FAILED"
    const val RUNNER_ERROR = "RUNNER_ERROR"
}

enum class SubagentStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
    TIMED_OUT,
}

enum class StepKind {
    TOOL_CALL,
    FINAL,
    ERROR,
}

/** Описание дочерней сессии, переданное оркестратору. */
data class SubagentSpec(
    val task: String,
    val role: String = DEFAULT_ROLE,
    val provider: String? = null,
    val model: String? = null,
    /** Инструменты, разрешённые сабагенту. Пустое множество — ни одного. */
    val allowedTools: Set<String> = emptySet(),
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_ROLE = "worker"
        const val DEFAULT_MAX_STEPS = 16
        const val DEFAULT_TIMEOUT_MS = 120_000L
    }
}

/** Ограничения оркестратора. */
data class SubagentConfig(
    val maxParallel: Int = 4,
    /** 0 — только корневые сессии; 1 — родитель может создать детей, дети — нет. */
    val maxDepth: Int = 1,
    val maxStepsCeiling: Int = 64,
    val maxTimeoutMs: Long = 600_000L,
) {
    init {
        require(maxParallel >= 1) { "maxParallel must be >= 1" }
        require(maxDepth >= 0) { "maxDepth must be >= 0" }
        require(maxStepsCeiling >= 1) { "maxStepsCeiling must be >= 1" }
        require(maxTimeoutMs >= 1) { "maxTimeoutMs must be >= 1" }
    }
}

/** Исключение при отклонённом spawn; несёт structured-ошибку. */
class SubagentException(val error: SubagentError) :
    Exception("${error.code}: ${error.reason}")

/** Один шаг (ход) дочерней сессии. */
data class SubagentStep(
    /** Номер шага, с 1. */
    val index: Int,
    val kind: StepKind,
    val tool: String? = null,
    val arguments: String = "",
    val output: String? = null,
    val text: String? = null,
    val error: SubagentError? = null,
    val durationMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("index", index)
        .put("kind", kind.name)
        .put("tool", tool ?: JSONObject.NULL)
        .put("arguments", arguments)
        .put("output", output ?: JSONObject.NULL)
        .put("text", text ?: JSONObject.NULL)
        .put("error", error?.toJson() ?: JSONObject.NULL)
        .put("durationMs", durationMs)

    companion object {
        fun fromJson(o: JSONObject): SubagentStep = SubagentStep(
            index = o.optInt("index", 0),
            kind = runCatching { StepKind.valueOf(o.optString("kind", StepKind.ERROR.name)) }
                .getOrDefault(StepKind.ERROR),
            tool = o.optNullableString("tool"),
            arguments = o.optString("arguments", ""),
            output = o.optNullableString("output"),
            text = o.optNullableString("text"),
            error = if (o.has("error") && !o.isNull("error")) {
                SubagentError.fromJson(o.getJSONObject("error"))
            } else {
                null
            },
            durationMs = o.optLong("durationMs", 0L),
        )
    }
}

/** Снимок дочерней сессии (потокобезопасно возвращается оркестратором). */
data class SubagentSession(
    val id: String,
    val parentId: String?,
    val depth: Int,
    val spec: SubagentSpec,
    val status: SubagentStatus,
    val steps: List<SubagentStep>,
    val output: String?,
    val error: SubagentError?,
    val childIds: List<String>,
    val createdAt: Long,
    val startedAt: Long?,
    val finishedAt: Long?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("parentId", parentId ?: JSONObject.NULL)
        .put("depth", depth)
        .put("task", spec.task)
        .put("role", spec.role)
        .put("provider", spec.provider ?: JSONObject.NULL)
        .put("model", spec.model ?: JSONObject.NULL)
        .put("allowedTools", JSONArray(spec.allowedTools.toList()))
        .put("maxSteps", spec.maxSteps)
        .put("timeoutMs", spec.timeoutMs)
        .put("status", status.name)
        .put("steps", JSONArray().also { arr -> steps.forEach { arr.put(it.toJson()) } })
        .put("output", output ?: JSONObject.NULL)
        .put("error", error?.toJson() ?: JSONObject.NULL)
        .put("childIds", JSONArray(childIds))
        .put("createdAt", createdAt)
        .put("startedAt", startedAt ?: JSONObject.NULL)
        .put("finishedAt", finishedAt ?: JSONObject.NULL)
}

/** Итог выполнения дочерней сессии. */
data class SubagentResult(
    val sessionId: String,
    val status: SubagentStatus,
    val output: String?,
    val error: SubagentError?,
    val steps: List<SubagentStep>,
    val durationMs: Long,
    val provider: String?,
    val model: String?,
    val role: String,
    val task: String,
    val parentId: String?,
) {
    val isSuccess: Boolean get() = status == SubagentStatus.COMPLETED

    fun toJson(): JSONObject = JSONObject()
        .put("sessionId", sessionId)
        .put("status", status.name)
        .put("output", output ?: JSONObject.NULL)
        .put("error", error?.toJson() ?: JSONObject.NULL)
        .put("steps", JSONArray().also { arr -> steps.forEach { arr.put(it.toJson()) } })
        .put("durationMs", durationMs)
        .put("provider", provider ?: JSONObject.NULL)
        .put("model", model ?: JSONObject.NULL)
        .put("role", role)
        .put("task", task)
        .put("parentId", parentId ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): SubagentResult = SubagentResult(
            sessionId = o.optString("sessionId", ""),
            status = runCatching {
                SubagentStatus.valueOf(o.optString("status", SubagentStatus.FAILED.name))
            }.getOrDefault(SubagentStatus.FAILED),
            output = o.optNullableString("output"),
            error = if (o.has("error") && !o.isNull("error")) {
                SubagentError.fromJson(o.getJSONObject("error"))
            } else {
                null
            },
            steps = parseSteps(o.optJSONArray("steps")),
            durationMs = o.optLong("durationMs", 0L),
            provider = o.optNullableString("provider"),
            model = o.optNullableString("model"),
            role = o.optString("role", SubagentSpec.DEFAULT_ROLE),
            task = o.optString("task", ""),
            parentId = o.optNullableString("parentId"),
        )

        private fun parseSteps(arr: JSONArray?): List<SubagentStep> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).map { SubagentStep.fromJson(arr.getJSONObject(it)) }
        }
    }
}

// ---------------------------------------------------------------------------
// Контракты инъекции (LLM/агентный цикл и инструменты)
// ---------------------------------------------------------------------------

/** Запрос на очередной шаг (ход модели) дочерней сессии. */
data class SubagentStepRequest(
    val sessionId: String,
    val parentId: String?,
    val task: String,
    val role: String,
    val provider: String?,
    val model: String?,
    val allowedTools: Set<String>,
    /** Номер запрашиваемого шага, с 1. */
    val stepNumber: Int,
    val maxSteps: Int,
    val history: List<SubagentStep>,
)

/** Решение, которое вернул runner на шаге. */
sealed class SubagentAction {
    data class Final(val text: String) : SubagentAction()
    data class ToolCall(val tool: String, val arguments: String = "") : SubagentAction()
    data class Fail(val error: SubagentError) : SubagentAction()
}

/** Инъекция LLM/цикла: выполняет один шаг дочерней сессии. */
fun interface SubagentRunner {
    fun nextStep(request: SubagentStepRequest): SubagentAction
}

/** Вызов разрешённого инструмента, подготовленный оркестратором. */
data class SubagentToolCall(
    val sessionId: String,
    val tool: String,
    val arguments: String,
)

/** Инъекция исполнения инструментов (в приложении — поверх ActionExecutor). */
fun interface SubagentToolExecutor {
    fun execute(call: SubagentToolCall): String
}

// ---------------------------------------------------------------------------
// Сериализация и форматирование
// ---------------------------------------------------------------------------

object SubagentCodec {
    fun stepsToJson(steps: List<SubagentStep>): String {
        val arr = JSONArray()
        steps.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun stepsFromJson(json: String): List<SubagentStep> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { SubagentStep.fromJson(arr.getJSONObject(it)) }
    }

    fun resultToJson(result: SubagentResult): String = result.toJson().toString()

    fun resultFromJson(json: String): SubagentResult = SubagentResult.fromJson(JSONObject(json))

    fun errorToJson(error: SubagentError): String = error.toJsonString()

    fun errorFromJson(json: String): SubagentError = SubagentError.fromJson(JSONObject(json))

    /** Текст результата дочерней сессии для инъекции в контекст родителя. */
    fun formatForParent(result: SubagentResult): String = buildString {
        append("[subagent ").append(result.sessionId).append("] ")
        append("status=").append(result.status.name)
        append(" role=").append(result.role)
        append(" provider=").append(result.provider ?: "default")
        append(" model=").append(result.model ?: "default")
        append(" steps=").append(result.steps.size)
        append(" durationMs=").append(result.durationMs)
        append('\n')
        append("task: ").append(result.task).append('\n')
        val error = result.error
        if (result.status == SubagentStatus.COMPLETED && error == null) {
            append("result:\n").append(result.output ?: "").append('\n')
        } else if (error != null) {
            append("error: ").append(error.code).append(" — ").append(error.reason).append('\n')
            if (error.hint.isNotBlank()) append("hint: ").append(error.hint).append('\n')
            if (!result.output.isNullOrBlank()) {
                append("partial result:\n").append(result.output).append('\n')
            }
        }
    }.trimEnd()
}

private fun JSONObject.optNullableString(name: String): String? =
    if (has(name) && !isNull(name)) optString(name) else null

// ---------------------------------------------------------------------------
// Оркестратор
// ---------------------------------------------------------------------------

class SubagentOrchestrator(
    private val runner: SubagentRunner,
    private val toolExecutor: SubagentToolExecutor = SubagentToolExecutor {
        throw IllegalStateException("tool executor is not configured")
    },
    private val config: SubagentConfig = SubagentConfig(),
    private val listener: ((SubagentResult) -> Unit)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    private class SessionState(
        val id: String,
        val parentId: String?,
        val depth: Int,
        val spec: SubagentSpec,
        val createdAt: Long,
    ) {
        val lock = Any()
        val finishedLatch = CountDownLatch(1)
        val steps = ArrayList<SubagentStep>()
        val childIds = ArrayList<String>()
        val abortRequested = AtomicBoolean(false)
        var status: SubagentStatus = SubagentStatus.PENDING
        var output: String? = null
        var error: SubagentError? = null
        var startedAt: Long? = null
        var finishedAt: Long? = null
        var started: Boolean = false
        var runningCounted: Boolean = false
        @Volatile var terminal: SubagentResult? = null
        @Volatile var thread: Thread? = null
        @Volatile var scheduled: ScheduledFuture<*>? = null
    }

    @Volatile private var closed = false
    private val sequence = AtomicInteger(0)
    private val runningCount = AtomicInteger(0)
    private val sessions = ConcurrentHashMap<String, SessionState>()
    private val parentResults = LinkedHashMap<String, MutableList<SubagentResult>>()
    private val parentLock = Any()

    private val workers: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "lldroid-subagent-worker").apply { isDaemon = true }
    }
    private val scheduler: ScheduledThreadPoolExecutor = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, "lldroid-subagent-timeout").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    private val currentSession = ThreadLocal<SessionState?>()

    // ------------------------------------------------------------------ spawn

    /**
     * Регистрирует дочернюю сессию. Бросает [SubagentException] со
     * structured-ошибкой при невалидной задаче/лимитах или рекурсии.
     *
     * Если spawn вызван из потока runner'а сабагента, родителем автоматически
     * становится эта сессия (обойти ограничение глубины через parentId=null
     * нельзя).
     */
    fun spawn(spec: SubagentSpec, parentId: String? = null): SubagentSession {
        val normalized = normalizeSpec(spec)
        val inside = currentSession.get()
        val effectiveParentId: String? = when {
            inside != null -> {
                if (parentId != null && parentId != inside.id) {
                    throw SubagentException(
                        SubagentError(
                            SubagentErrorCodes.INVALID_PARENT,
                            "Subagent cannot spawn for another parent '$parentId'",
                            "Omit parentId or pass its own session id",
                        ),
                    )
                }
                inside.id
            }
            else -> parentId
        }
        val parentState = effectiveParentId?.let { sessions[it] }
        // Внешний parentId (например, id чата) — это корневой родитель с depth=0.
        // Завершённый/терминальный родитель-сабагент не должен принимать детей.
        if (parentState != null && parentState.terminal != null) {
            throw SubagentException(
                SubagentError(
                    SubagentErrorCodes.INVALID_PARENT,
                    "Parent subagent '$effectiveParentId' has already finished",
                    "Omit parentId or pass a running parent session id",
                ),
            )
        }
        val depth = if (parentState != null) parentState.depth + 1 else 0
        if (depth > config.maxDepth) {
            throw SubagentException(
                SubagentError(
                    SubagentErrorCodes.RECURSION_FORBIDDEN,
                    "Subagent nesting depth $depth exceeds limit ${config.maxDepth}",
                    "Do not spawn nested subagents; return the result to the parent",
                ),
            )
        }
        val id = "subagent-${sequence.incrementAndGet()}"
        val state = SessionState(
            id = id,
            parentId = effectiveParentId,
            depth = depth,
            spec = normalized,
            createdAt = clock(),
        )
        sessions[id] = state
        if (parentState != null) {
            synchronized(parentState.lock) { parentState.childIds.add(id) }
        }
        return snapshot(state)
    }

    private fun normalizeSpec(spec: SubagentSpec): SubagentSpec {
        val task = spec.task.trim()
        if (task.isEmpty()) {
            throw SubagentException(
                SubagentError(
                    SubagentErrorCodes.INVALID_TASK,
                    "Subagent task is blank",
                    "Provide a concrete task for the child session",
                ),
            )
        }
        val role = spec.role.trim()
        if (role.isEmpty() || role.length > 64) {
            throw SubagentException(
                SubagentError(
                    SubagentErrorCodes.INVALID_ROLE,
                    "Subagent role must be 1..64 characters",
                ),
            )
        }
        if (spec.maxSteps < 1 || spec.maxSteps > config.maxStepsCeiling) {
            throw SubagentException(
                SubagentError(
                    SubagentErrorCodes.INVALID_LIMITS,
                    "maxSteps=${spec.maxSteps} is outside 1..${config.maxStepsCeiling}",
                ),
            )
        }
        if (spec.timeoutMs < 1 || spec.timeoutMs > config.maxTimeoutMs) {
            throw SubagentException(
                SubagentError(
                    SubagentErrorCodes.INVALID_LIMITS,
                    "timeoutMs=${spec.timeoutMs} is outside 1..${config.maxTimeoutMs}",
                ),
            )
        }
        val tools = spec.allowedTools
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        return spec.copy(
            task = task,
            role = role,
            provider = spec.provider?.trim()?.takeIf { it.isNotEmpty() },
            model = spec.model?.trim()?.takeIf { it.isNotEmpty() },
            allowedTools = tools,
        )
    }

    // -------------------------------------------------------------------- run

    /** spawn + синхронное выполнение до результата. */
    fun run(spec: SubagentSpec, parentId: String? = null): SubagentResult =
        run(spawn(spec, parentId).id)

    /**
     * Запускает сессию (если ещё не запущена) и блокируется до её завершения.
     * Никогда не бросает: ошибки возвращаются в [SubagentResult.error].
     * Безопасен для параллельных вызовов с разными id.
     */
    fun run(sessionId: String): SubagentResult {
        val state = sessions[sessionId] ?: return unknownSessionResult(sessionId)

        val caller = currentSession.get()
        if (caller != null && (caller.id == sessionId || isAncestorOf(state, caller))) {
            return SubagentResult(
                sessionId = sessionId,
                status = SubagentStatus.FAILED,
                output = null,
                error = SubagentError(
                    SubagentErrorCodes.DEADLOCK_FORBIDDEN,
                    "A subagent cannot synchronously run itself or its ancestor '$sessionId'",
                    "Use spawn and let the parent continue asynchronously",
                ),
                steps = emptyList(),
                durationMs = 0L,
                provider = state.spec.provider,
                model = state.spec.model,
                role = state.spec.role,
                task = state.spec.task,
                parentId = state.parentId,
            )
        }

        var rejected: SubagentError? = null
        synchronized(state.lock) {
            state.terminal?.let { return it }
            if (!state.started) {
                if (closed) {
                    rejected = SubagentError(
                        SubagentErrorCodes.RUNNER_ERROR,
                        "Subagent runner is closed",
                        "Create a new SubagentOrchestrator",
                    )
                } else {
                    var acquired = false
                    while (true) {
                        val cur = runningCount.get()
                        if (cur >= config.maxParallel) break
                        if (runningCount.compareAndSet(cur, cur + 1)) {
                            acquired = true
                            break
                        }
                    }
                    if (!acquired) {
                        rejected = SubagentError(
                            SubagentErrorCodes.MAX_PARALLEL,
                            "Parallel subagent limit ${config.maxParallel} reached",
                            "Wait for a running subagent to finish or raise maxParallel",
                            retryable = true,
                        )
                    } else {
                        state.started = true
                        state.runningCounted = true
                        state.status = SubagentStatus.RUNNING
                        state.startedAt = clock()
                        val delay = state.spec.timeoutMs.coerceAtLeast(1L)
                        try {
                            state.scheduled = scheduler.schedule(
                                { onTimeout(state) },
                                delay,
                                TimeUnit.MILLISECONDS,
                            )
                            workers.execute { runWorker(state) }
                        } catch (e: java.util.concurrent.RejectedExecutionException) {
                            state.scheduled?.cancel(false)
                            state.scheduled = null
                            rejected = SubagentError(
                                SubagentErrorCodes.RUNNER_ERROR,
                                "Subagent worker pool rejected the task: ${e.message ?: "closed"}",
                                "Create a new SubagentOrchestrator",
                            )
                        }
                    }
                }
            }
        }
        if (rejected != null) {
            finish(state, SubagentStatus.FAILED, null, rejected)
            return state.terminal ?: unknownSessionResult(sessionId)
        }
        var interrupted = false
        while (true) {
            try {
                state.finishedLatch.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        return state.terminal ?: unknownSessionResult(sessionId)
    }

    /** Асинхронный запуск: результат доступен через [CompletableFuture]. */
    fun submit(sessionId: String): CompletableFuture<SubagentResult> =
        CompletableFuture.supplyAsync({ run(sessionId) }, workers)

    /**
     * Параллельный запуск нескольких сабагентов. Возвращает результаты в
     * порядке переданных спецификаций. При отказе spawn (например, рекурсия)
     * уже созданные сессии отменяются и исключение пробрасывается.
     */
    fun runParallel(
        specs: List<SubagentSpec>,
        parentId: String? = null,
    ): List<SubagentResult> {
        val created = ArrayList<SubagentSession>(specs.size)
        try {
            for (spec in specs) created.add(spawn(spec, parentId))
        } catch (e: Throwable) {
            created.forEach { cancel(it.id, "sibling spawn failed") }
            throw e
        }
        val futures = created.map { session -> submit(session.id) }
        return futures.map { it.join() }
    }

    // ----------------------------------------------------------------- cancel

    /**
     * Отменяет ожидающую или выполняющуюся сессию. Возвращает false, если
     * сессия уже завершена или не найдена.
     */
    fun cancel(sessionId: String, reason: String = "Cancelled by parent"): Boolean {
        val state = sessions[sessionId] ?: return false
        val error = SubagentError(
            SubagentErrorCodes.CANCELLED,
            reason.ifBlank { "Cancelled" },
            "Subagent was cancelled before completion",
            retryable = true,
        )
        return requestAbort(state, SubagentStatus.CANCELLED, error)
    }

    // --------------------------------------------------------------- контроль

    private fun onTimeout(state: SessionState) {
        val error = SubagentError(
            SubagentErrorCodes.TIME_LIMIT,
            "Subagent exceeded timeout ${state.spec.timeoutMs} ms",
            "Split the task or increase timeoutMs",
            retryable = true,
        )
        requestAbort(state, SubagentStatus.TIMED_OUT, error)
    }

    private fun requestAbort(
        state: SessionState,
        status: SubagentStatus,
        error: SubagentError,
    ): Boolean {
        val startedWorker: Boolean
        synchronized(state.lock) {
            if (state.terminal != null) return false
            startedWorker = state.started
            state.abortRequested.set(true)
        }
        // Завершаем сразу, чтобы вызывающий run() не ждал поток, который
        // может игнорировать interrupt.
        finish(state, status, null, error)
        if (startedWorker) state.thread?.interrupt()
        return true
    }

    private fun runWorker(state: SessionState) {
        val previous = currentSession.get()
        currentSession.set(state)
        state.thread = Thread.currentThread()
        val deadline = (state.startedAt ?: clock()) + state.spec.timeoutMs
        try {
            var stepNumber = 1
            while (true) {
                if (state.terminal != null) return
                if (stepNumber > state.spec.maxSteps) {
                    finish(
                        state,
                        SubagentStatus.FAILED,
                        null,
                        SubagentError(
                            SubagentErrorCodes.STEP_LIMIT,
                            "Subagent exceeded step limit ${state.spec.maxSteps}",
                            "Ask for a narrower task or raise maxSteps",
                        ),
                    )
                    return
                }
                if (clock() >= deadline) {
                    onTimeout(state)
                    return
                }
                val history = synchronized(state.lock) { state.steps.toList() }
                val request = SubagentStepRequest(
                    sessionId = state.id,
                    parentId = state.parentId,
                    task = state.spec.task,
                    role = state.spec.role,
                    provider = state.spec.provider,
                    model = state.spec.model,
                    allowedTools = state.spec.allowedTools,
                    stepNumber = stepNumber,
                    maxSteps = state.spec.maxSteps,
                    history = history,
                )
                val stepStart = clock()
                val action: SubagentAction = try {
                    runner.nextStep(request)
                } catch (_: InterruptedException) {
                    abortFromWorker(state)
                    return
                } catch (e: CancellationException) {
                    abortFromWorker(state)
                    return
                } catch (e: Throwable) {
                    if (state.terminal != null) return
                    finish(
                        state,
                        SubagentStatus.FAILED,
                        null,
                        SubagentError(
                            SubagentErrorCodes.RUNNER_ERROR,
                            e.message ?: e.javaClass.simpleName,
                            "Runner failed on step $stepNumber",
                            retryable = true,
                        ),
                    )
                    return
                }
                if (state.terminal != null) return
                if (clock() >= deadline) {
                    onTimeout(state)
                    return
                }
                val elapsed = (clock() - stepStart).coerceAtLeast(0L)
                when (action) {
                    is SubagentAction.Final -> {
                        appendStep(
                            state,
                            SubagentStep(
                                index = stepNumber,
                                kind = StepKind.FINAL,
                                text = action.text,
                                durationMs = elapsed,
                            ),
                        )
                        finish(state, SubagentStatus.COMPLETED, action.text, null)
                        return
                    }

                    is SubagentAction.Fail -> {
                        appendStep(
                            state,
                            SubagentStep(
                                index = stepNumber,
                                kind = StepKind.ERROR,
                                error = action.error,
                                durationMs = elapsed,
                            ),
                        )
                        finish(state, SubagentStatus.FAILED, null, action.error)
                        return
                    }

                    is SubagentAction.ToolCall -> {
                        val tool = action.tool.trim()
                        if (tool.isEmpty()) {
                            val err = SubagentError(
                                SubagentErrorCodes.INVALID_TOOL,
                                "Tool name is empty",
                                "Return a tool name from the allowed list",
                            )
                            appendStep(
                                state,
                                SubagentStep(
                                    index = stepNumber,
                                    kind = StepKind.TOOL_CALL,
                                    tool = tool,
                                    arguments = action.arguments,
                                    error = err,
                                    durationMs = elapsed,
                                ),
                            )
                            finish(state, SubagentStatus.FAILED, null, err)
                            return
                        }
                        if (tool !in state.spec.allowedTools) {
                            val allowed = state.spec.allowedTools.sorted().joinToString(", ")
                            val err = SubagentError(
                                SubagentErrorCodes.TOOL_NOT_ALLOWED,
                                "Tool '$tool' is not allowed for this subagent",
                                if (allowed.isEmpty()) {
                                    "No tools are allowed for this subagent"
                                } else {
                                    "Allowed tools: $allowed"
                                },
                            )
                            appendStep(
                                state,
                                SubagentStep(
                                    index = stepNumber,
                                    kind = StepKind.TOOL_CALL,
                                    tool = tool,
                                    arguments = action.arguments,
                                    error = err,
                                    durationMs = elapsed,
                                ),
                            )
                            finish(state, SubagentStatus.FAILED, null, err)
                            return
                        }
                        val toolStarted = clock()
                        val output: String = try {
                            toolExecutor.execute(
                                SubagentToolCall(
                                    sessionId = state.id,
                                    tool = tool,
                                    arguments = action.arguments,
                                ),
                            )
                        } catch (_: InterruptedException) {
                            abortFromWorker(state)
                            return
                        } catch (e: Throwable) {
                            if (state.terminal != null) return
                            val err = SubagentError(
                                SubagentErrorCodes.TOOL_FAILED,
                                "Tool '$tool' failed: ${e.message ?: e.javaClass.simpleName}",
                                "Check tool arguments or try another approach",
                                retryable = true,
                            )
                            val toolElapsed =
                                elapsed + (clock() - toolStarted).coerceAtLeast(0L)
                            appendStep(
                                state,
                                SubagentStep(
                                    index = stepNumber,
                                    kind = StepKind.TOOL_CALL,
                                    tool = tool,
                                    arguments = action.arguments,
                                    error = err,
                                    durationMs = toolElapsed,
                                ),
                            )
                            finish(state, SubagentStatus.FAILED, null, err)
                            return
                        }
                        val toolElapsed = elapsed + (clock() - toolStarted).coerceAtLeast(0L)
                        appendStep(
                            state,
                            SubagentStep(
                                index = stepNumber,
                                kind = StepKind.TOOL_CALL,
                                tool = tool,
                                arguments = action.arguments,
                                output = output,
                                durationMs = toolElapsed,
                            ),
                        )
                        stepNumber++
                    }
                }
            }
        } finally {
            // Не оставляем флаг прерывания потоку пула.
            Thread.interrupted()
            currentSession.set(previous)
        }
    }

    private fun abortFromWorker(state: SessionState) {
        // Если завершение (cancel/timeout) уже зафиксировано — выходим.
        val existing = state.terminal
        if (existing != null) {
            Thread.interrupted() // сброс флага прерывания
            return
        }
        val error = SubagentError(
            SubagentErrorCodes.CANCELLED,
            "Subagent runner was interrupted",
            "Subagent was cancelled before completion",
            retryable = true,
        )
        finish(state, SubagentStatus.CANCELLED, null, error)
        Thread.interrupted()
    }

    private fun appendStep(state: SessionState, step: SubagentStep) {
        synchronized(state.lock) {
            if (state.terminal != null) return
            state.steps.add(step)
        }
    }

    private fun finish(
        state: SessionState,
        status: SubagentStatus,
        output: String?,
        error: SubagentError?,
    ) {
        val result: SubagentResult
        val counted: Boolean
        synchronized(state.lock) {
            if (state.terminal != null) return
            state.status = status
            state.output = output
            state.error = error
            state.finishedAt = clock()
            counted = state.runningCounted
            state.runningCounted = false
            val started = state.startedAt ?: state.createdAt
            val res = SubagentResult(
                sessionId = state.id,
                status = status,
                output = output,
                error = error,
                steps = state.steps.toList(),
                durationMs = ((state.finishedAt ?: 0L) - started).coerceAtLeast(0L),
                provider = state.spec.provider,
                model = state.spec.model,
                role = state.spec.role,
                task = state.spec.task,
                parentId = state.parentId,
            )
            state.terminal = res
            result = res
        }
        if (counted) runningCount.decrementAndGet()
        state.scheduled?.cancel(false)
        val r = result
        val parentId = state.parentId
        if (parentId != null) {
            synchronized(parentLock) {
                parentResults.getOrPut(parentId) { ArrayList() }.add(r)
            }
        }
        try {
            listener?.invoke(r)
        } catch (_: Throwable) {
            // Слушатель не должен ломать завершение сессии.
        }
        state.finishedLatch.countDown()
    }

    // ---------------------------------------------------------------- запросы

    fun session(sessionId: String): SubagentSession? =
        sessions[sessionId]?.let { snapshot(it) }

    fun sessions(): List<SubagentSession> =
        sessions.values.sortedBy { it.createdAt }.map { snapshot(it) }

    /** Завершённые дочерние результаты для родителя (в порядке завершения). */
    fun resultsForParent(parentId: String): List<SubagentResult> =
        synchronized(parentLock) { parentResults[parentId]?.toList() ?: emptyList() }

    /**
     * Забирает и форматирует результаты детей для инъекции в контекст
     * родителя. Возвращает null, если результатов нет.
     */
    fun takeParentMessage(parentId: String): String? {
        val results = synchronized(parentLock) {
            parentResults.remove(parentId)?.toList() ?: emptyList()
        }
        if (results.isEmpty()) return null
        return results.joinToString("\n\n") { SubagentCodec.formatForParent(it) }
    }

    private fun snapshot(state: SessionState): SubagentSession = synchronized(state.lock) {
        SubagentSession(
            id = state.id,
            parentId = state.parentId,
            depth = state.depth,
            spec = state.spec,
            status = state.status,
            steps = state.steps.toList(),
            output = state.output,
            error = state.error,
            childIds = state.childIds.toList(),
            createdAt = state.createdAt,
            startedAt = state.startedAt,
            finishedAt = state.finishedAt,
        )
    }

    private fun isAncestorOf(candidateAncestor: SessionState, node: SessionState): Boolean {
        val visited = HashSet<String>()
        var parentId = node.parentId
        while (parentId != null && visited.add(parentId)) {
            if (parentId == candidateAncestor.id) return true
            parentId = sessions[parentId]?.parentId
        }
        return false
    }

    private fun unknownSessionResult(sessionId: String): SubagentResult = SubagentResult(
        sessionId = sessionId,
        status = SubagentStatus.FAILED,
        output = null,
        error = SubagentError(
            SubagentErrorCodes.UNKNOWN_SESSION,
            "Subagent session '$sessionId' not found",
            "Spawn a session first",
        ),
        steps = emptyList(),
        durationMs = 0L,
        provider = null,
        model = null,
        role = SubagentSpec.DEFAULT_ROLE,
        task = "",
        parentId = null,
    )

    override fun close() {
        closed = true
        scheduler.shutdownNow()
        workers.shutdownNow()
    }
}
