package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Состояние фоновой задачи в очереди.
 *
 * QUEUED — ожидает запуска (в т.ч. отложенная или с невыполненными зависимостями);
 * RUNNING — выполняется;
 * DONE — успешно завершена;
 * ERROR — завершилась ошибкой (структурированный [TaskError]);
 * STOPPED — остановлена пользователем (можно вернуть в очередь через [TaskQueue.requeue]);
 * CANCELLED — отменена (повторно не запускается).
 */
enum class QueueTaskState {
    QUEUED,
    RUNNING,
    DONE,
    ERROR,
    STOPPED,
    CANCELLED,
    ;

    val wireName: String get() = name.lowercase(Locale.US)

    val isTerminal: Boolean
        get() = this == DONE || this == ERROR || this == STOPPED || this == CANCELLED

    companion object {
        fun fromWire(raw: String?): QueueTaskState? = when (raw?.trim()?.lowercase(Locale.US)) {
            "queued" -> QUEUED
            "running" -> RUNNING
            "done" -> DONE
            "error" -> ERROR
            "stopped" -> STOPPED
            "cancelled", "canceled" -> CANCELLED
            else -> null
        }
    }
}

/** Структурированная ошибка задачи: код, сообщение, признак повтора, подсказка и детали. */
data class TaskError(
    val code: String,
    val message: String,
    val retryable: Boolean = false,
    val hint: String? = null,
    val details: Map<String, String> = emptyMap(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("code", code)
            .put("message", message)
            .put("retryable", retryable)
        if (hint != null) o.put("hint", hint)
        if (details.isNotEmpty()) {
            val d = JSONObject()
            for ((k, v) in details) d.put(k, v)
            o.put("details", d)
        }
        return o
    }

    fun toModelText(): String = buildString {
        append(code).append(": ").append(message)
        if (!hint.isNullOrBlank()) append(" (").append(hint).append(")")
    }

    companion object {
        const val CODE_RUNNER_ERROR = "RUNNER_ERROR"
        const val CODE_DEPENDENCY_FAILED = "DEPENDENCY_FAILED"
        const val CODE_TASK_FAILED = "TASK_FAILED"

        fun fromJson(o: JSONObject?): TaskError? {
            if (o == null) return null
            val code = o.optString("code", "")
            val message = o.optString("message", "")
            if (code.isBlank() && message.isBlank()) return null
            val details = LinkedHashMap<String, String>()
            o.optJSONObject("details")?.let { d ->
                val keys = d.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    details[k] = d.optString(k, "")
                }
            }
            return TaskError(
                code = code.ifBlank { CODE_TASK_FAILED },
                message = message,
                retryable = o.optBoolean("retryable", false),
                hint = optNullableString(o, "hint"),
                details = details,
            )
        }
    }
}

/** Итог выполнения задачи, который возвращает runner. */
sealed class TaskResult {
    data class Success(val output: String = "") : TaskResult()
    data class Failure(val error: TaskError) : TaskResult()
}

/**
 * Задача очереди. Иммутабельный снимок: изменения состояний создают новую копию
 * внутри [TaskQueue], а наружу отдаются копии.
 */
data class QueueTask(
    val id: String,
    val title: String,
    val payload: String = "",
    val priority: Int = 0,
    val state: QueueTaskState = QueueTaskState.QUEUED,
    val dependsOn: List<String> = emptyList(),
    /** Момент (epoch ms), раньше которого задача не запускается; null — без задержки. */
    val delayedAt: Long? = null,
    /** Сколько раз задача уже запускалась. */
    val attempts: Int = 0,
    /** Максимальное число попыток (1 = без повторов). */
    val maxAttempts: Int = 1,
    val createdAt: Long = 0L,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val result: String? = null,
    val error: TaskError? = null,
    val progress: String? = null,
    val sequence: Long = 0L,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("payload", payload)
            .put("priority", priority)
            .put("state", state.wireName)
            .put("dependsOn", JSONArray(dependsOn))
            .put("attempts", attempts)
            .put("maxAttempts", maxAttempts)
            .put("createdAt", createdAt)
            .put("sequence", sequence)
        if (delayedAt != null) o.put("delayedAt", delayedAt)
        if (startedAt != null) o.put("startedAt", startedAt)
        if (finishedAt != null) o.put("finishedAt", finishedAt)
        if (result != null) o.put("result", result)
        if (progress != null) o.put("progress", progress)
        if (error != null) o.put("error", error.toJson())
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): QueueTask? {
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) return null
            val state = QueueTaskState.fromWire(o.optString("state", "queued")) ?: return null
            val deps = ArrayList<String>()
            o.optJSONArray("dependsOn")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val dep = arr.optString(i, "").trim()
                    if (dep.isNotEmpty() && dep != id && !deps.contains(dep)) deps.add(dep)
                }
            }
            return QueueTask(
                id = id,
                title = o.optString("title", ""),
                payload = o.optString("payload", ""),
                priority = o.optInt("priority", 0),
                state = state,
                dependsOn = deps,
                delayedAt = optNullableLong(o, "delayedAt"),
                attempts = o.optInt("attempts", 0).coerceAtLeast(0),
                maxAttempts = o.optInt("maxAttempts", 1).coerceAtLeast(1),
                createdAt = o.optLong("createdAt", 0L),
                startedAt = optNullableLong(o, "startedAt"),
                finishedAt = optNullableLong(o, "finishedAt"),
                result = optNullableString(o, "result"),
                error = TaskError.fromJson(o.optJSONObject("error")),
                progress = optNullableString(o, "progress"),
                sequence = o.optLong("sequence", 0L),
            )
        }
    }
}

/** События очереди для UI/логов. Приходят синхронно из потока, меняющего состояние. */
sealed class TaskQueueEvent {
    data class TaskQueued(val task: QueueTask) : TaskQueueEvent()
    data class TaskStarted(val task: QueueTask) : TaskQueueEvent()
    data class TaskProgress(val taskId: String, val progress: String) : TaskQueueEvent()
    data class TaskRetrying(val task: QueueTask, val error: TaskError) : TaskQueueEvent()
    data class TaskFinished(val task: QueueTask) : TaskQueueEvent()
}

/**
 * Уведомление о завершении фоновой задачи (DONE/ERROR) для передачи модели.
 * [toModelText] даёт готовый текст сообщения; [TaskQueue.drainNotices] забирает
 * накопленные уведомления и очищает их.
 */
data class TaskCompletionNotice(
    val taskId: String,
    val title: String,
    val state: QueueTaskState,
    val result: String? = null,
    val error: TaskError? = null,
    val finishedAt: Long = 0L,
) {
    fun toModelText(): String = buildString {
        append("Фоновая задача ").append(taskId)
        if (title.isNotBlank()) append(" «").append(title).append("»")
        append(" завершена: ").append(state.wireName)
        when (state) {
            QueueTaskState.DONE -> if (!result.isNullOrBlank()) {
                append(". Результат: ").append(result)
            }
            QueueTaskState.ERROR -> error?.let { append(". Ошибка: ").append(it.toModelText()) }
            else -> Unit
        }
    }
}

/** Персистентный снимок очереди для сохранения/восстановления из JSON. */
data class TaskQueueSnapshot(
    val version: Int = CURRENT_VERSION,
    val nextSequence: Long = 1L,
    val tasks: List<QueueTask> = emptyList(),
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        for (t in tasks) arr.put(t.toJson())
        return JSONObject()
            .put("version", version)
            .put("nextSequence", nextSequence)
            .put("tasks", arr)
    }

    fun toJsonString(): String = toJson().toString()

    companion object {
        const val CURRENT_VERSION = 1

        fun fromJson(o: JSONObject): TaskQueueSnapshot? {
            if (o.optInt("version", 0) != CURRENT_VERSION) return null
            val arr = o.optJSONArray("tasks") ?: return null
            val list = ArrayList<QueueTask>()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val raw = arr.optJSONObject(i) ?: continue
                val task = QueueTask.fromJson(raw) ?: continue
                if (!seen.add(task.id)) continue
                list.add(task)
            }
            val maxSequence = list.maxOfOrNull { it.sequence } ?: 0L
            val nextSequence = maxOf(o.optLong("nextSequence", 1L), maxSequence + 1L, 1L)
            return TaskQueueSnapshot(version = CURRENT_VERSION, nextSequence = nextSequence, tasks = list)
        }

        fun fromJsonString(raw: String): TaskQueueSnapshot? = try {
            fromJson(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Запускает задачу. [start] не должен блокировать поток очереди: хост запускает
 * работу асинхронно и позже вызывает [TaskHandle.succeed]/[TaskHandle.fail]
 * (допустимо и синхронно из [start]). [cancel] вызывается при отмене/остановке
 * выполняющейся задачи; бросать исключения из него не следует.
 */
interface TaskRunner {
    fun start(task: QueueTask, handle: TaskQueue.TaskHandle)
    fun cancel(taskId: String) {}
}

/**
 * Чистая Kotlin-машина состояний очереди фоновых задач.
 *
 * Возможности: приоритеты (больше — раньше, при равенстве FIFO по sequence),
 * лимит параллельности [maxParallel], зависимости [QueueTask.dependsOn],
 * отложенный запуск [QueueTask.delayedAt], повторные попытки (retryable-ошибки
 * до [QueueTask.maxAttempts], с задержкой [retryDelayMs]), отмена [cancel],
 * остановка [stop]/[stopAll]/[stopRunning], возврат в очередь [requeue],
 * снимок/восстановление из JSON, уведомления модели о завершении.
 *
 * Время и runner инжектируются — состояние полностью детерминируется вызовами
 * [tick]/[complete]/[cancel]/[stop]. Все публичные методы потокобезопасны
 * (внутренний lock); runner.start вызывается под lock, поэтому должен
 * возвращаться быстро.
 */
class TaskQueue(
    private val runner: TaskRunner,
    private val clock: () -> Long = { System.currentTimeMillis() },
    maxParallel: Int = 1,
    retryDelayMs: Long = 0L,
) {
    private val lock = Any()
    private val tasks = LinkedHashMap<String, QueueTask>()
    private var nextSequence = 1L
    private val notices = ArrayList<TaskCompletionNotice>()
    private var pumping = false

    /** Задержка перед повтором после retryable-ошибки, мс (0 — без задержки). */
    var retryDelayMs: Long = retryDelayMs.coerceAtLeast(0L)

    /** Лимит одновременно выполняющихся задач (>= 1). Увеличение сразу запускает ожидающие. */
    var maxParallel: Int = maxParallel.coerceAtLeast(1)
        set(value) {
            val v = value.coerceAtLeast(1)
            synchronized(lock) {
                if (field != v) {
                    field = v
                    pumpLocked(clock())
                }
            }
        }

    /** Необязательный слушатель событий (вызывается под lock, не блокировать). */
    var onEvent: ((TaskQueueEvent) -> Unit)? = null

    /**
     * Добавляет задачу в очередь. Автозапуска нет — вызовите [tick].
     * Бросает IllegalArgumentException при пустом/дублирующемся id, самозависимости
     * или ссылке на неизвестную зависимость.
     */
    fun submit(
        id: String,
        title: String,
        payload: String = "",
        priority: Int = 0,
        dependsOn: List<String> = emptyList(),
        delayedAt: Long? = null,
        maxAttempts: Int = 1,
        nowMs: Long = clock(),
    ): QueueTask {
        synchronized(lock) {
            val cleanId = id.trim()
            require(cleanId.isNotEmpty()) { "task id must not be blank" }
            require(!tasks.containsKey(cleanId)) { "task '$cleanId' already exists" }
            val deps = dependsOn.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            for (dep in deps) {
                require(dep != cleanId) { "task '$cleanId' cannot depend on itself" }
                require(tasks.containsKey(dep)) { "unknown dependency '$dep' for task '$cleanId'" }
            }
            val task = QueueTask(
                id = cleanId,
                title = title,
                payload = payload,
                priority = priority,
                state = QueueTaskState.QUEUED,
                dependsOn = deps,
                delayedAt = delayedAt,
                attempts = 0,
                maxAttempts = maxAttempts.coerceAtLeast(1),
                createdAt = nowMs,
                sequence = nextSequence++,
            )
            tasks[cleanId] = task
            emit(TaskQueueEvent.TaskQueued(task))
            return task
        }
    }

    fun get(taskId: String): QueueTask? = synchronized(lock) { tasks[taskId] }

    fun allTasks(): List<QueueTask> = synchronized(lock) { tasks.values.toList() }

    fun tasksInState(state: QueueTaskState): List<QueueTask> =
        synchronized(lock) { tasks.values.filter { it.state == state } }

    fun runningCount(): Int = synchronized(lock) { tasks.values.count { it.state == QueueTaskState.RUNNING } }

    /**
     * Продвигает машину: помечает зависимые от проваленных/отменённых задач как
     * ERROR(DEPENDENCY_FAILED), запускает готовые задачи (delayedAt <= nowMs,
     * зависимости DONE) в пределах [maxParallel]. Уже запущенные задачи не трогает.
     */
    fun tick(nowMs: Long = clock()) {
        synchronized(lock) { pumpLocked(nowMs) }
    }

    /** Завершает выполняющуюся задачу результатом [result]. false — задача не RUNNING. */
    fun complete(taskId: String, result: TaskResult, nowMs: Long = clock()): Boolean =
        completeInternal(taskId, expectedAttempt = null, result = result, nowMs = nowMs)

    private fun completeInternal(
        taskId: String,
        expectedAttempt: Int?,
        result: TaskResult,
        nowMs: Long,
    ): Boolean {
        synchronized(lock) {
            val current = tasks[taskId] ?: return false
            if (current.state != QueueTaskState.RUNNING) return false
            if (expectedAttempt != null && current.attempts != expectedAttempt) return false
            when (result) {
                is TaskResult.Success -> {
                    val done = current.copy(
                        state = QueueTaskState.DONE,
                        result = result.output,
                        error = null,
                        finishedAt = nowMs,
                        progress = null,
                    )
                    tasks[taskId] = done
                    emit(TaskQueueEvent.TaskFinished(done))
                    addNoticeLocked(done)
                }
                is TaskResult.Failure -> {
                    val err = result.error
                    if (err.retryable && current.attempts < current.maxAttempts) {
                        val retried = current.copy(
                            state = QueueTaskState.QUEUED,
                            delayedAt = if (retryDelayMs > 0L) nowMs + retryDelayMs else null,
                            startedAt = null,
                            finishedAt = null,
                            error = null,
                            progress = null,
                        )
                        tasks[taskId] = retried
                        emit(TaskQueueEvent.TaskRetrying(retried, err))
                    } else {
                        val failed = current.copy(
                            state = QueueTaskState.ERROR,
                            error = err,
                            finishedAt = nowMs,
                            progress = null,
                        )
                        tasks[taskId] = failed
                        emit(TaskQueueEvent.TaskFinished(failed))
                        addNoticeLocked(failed)
                    }
                }
            }
            resolveDependenciesLocked(nowMs)
            pumpLocked(nowMs)
            return true
        }
    }

    /**
     * Отменяет задачу: QUEUED/STOPPED → CANCELLED, RUNNING → CANCELLED с вызовом
     * [TaskRunner.cancel]. Терминальные DONE/ERROR/CANCELLED игнорируются.
     * Для зависимых задач отмена зависимости приводит к ERROR(DEPENDENCY_FAILED).
     */
    fun cancel(taskId: String, nowMs: Long = clock()): Boolean {
        var cancelRunner = false
        val changed = synchronized(lock) {
            val current = tasks[taskId] ?: return@synchronized false
            val wasRunning = current.state == QueueTaskState.RUNNING
            when (current.state) {
                QueueTaskState.QUEUED, QueueTaskState.RUNNING, QueueTaskState.STOPPED -> {
                    val cancelled = current.copy(
                        state = QueueTaskState.CANCELLED,
                        finishedAt = nowMs,
                        error = null,
                        progress = null,
                    )
                    tasks[taskId] = cancelled
                    cancelRunner = wasRunning
                    emit(TaskQueueEvent.TaskFinished(cancelled))
                    resolveDependenciesLocked(nowMs)
                    true
                }
                QueueTaskState.DONE, QueueTaskState.ERROR, QueueTaskState.CANCELLED -> false
            }
        }
        if (changed) {
            // Сначала будим/убиваем старый runner, и только потом занимаем
            // освободившийся слот следующей задачей.
            if (cancelRunner) safeCancelRunner(taskId)
            synchronized(lock) { pumpLocked(nowMs) }
        }
        return changed
    }

    /**
     * Останавливает задачу (QUEUED/RUNNING → STOPPED). Выполняющаяся задача
     * получает [TaskRunner.cancel]. В отличие от отмены, STOPPED можно вернуть
     * в очередь через [requeue]; зависимые от STOPPED задачи ждут, а не падают.
     */
    fun stop(taskId: String, nowMs: Long = clock()): Boolean {
        var cancelRunner = false
        val changed = synchronized(lock) {
            val current = tasks[taskId] ?: return@synchronized false
            val wasRunning = current.state == QueueTaskState.RUNNING
            when (current.state) {
                QueueTaskState.QUEUED, QueueTaskState.RUNNING -> {
                    val stopped = current.copy(
                        state = QueueTaskState.STOPPED,
                        finishedAt = nowMs,
                        progress = null,
                    )
                    tasks[taskId] = stopped
                    cancelRunner = wasRunning
                    emit(TaskQueueEvent.TaskFinished(stopped))
                    resolveDependenciesLocked(nowMs)
                    true
                }
                QueueTaskState.DONE, QueueTaskState.ERROR, QueueTaskState.STOPPED, QueueTaskState.CANCELLED -> false
            }
        }
        if (changed) {
            if (cancelRunner) safeCancelRunner(taskId)
            synchronized(lock) { pumpLocked(nowMs) }
        }
        return changed
    }

    /** Останавливает все выполняющиеся задачи; освободившиеся слоты занимают ожидающие. */
    fun stopRunning(nowMs: Long = clock()): Int {
        val ids = synchronized(lock) {
            tasks.values.filter { it.state == QueueTaskState.RUNNING }.map { it.id }
        }
        var count = 0
        for (id in ids) {
            if (stop(id, nowMs)) count++
        }
        return count
    }

    /** Атомарно останавливает все QUEUED и RUNNING задачи. */
    fun stopAll(nowMs: Long = clock()): Int {
        val toCancel = ArrayList<String>()
        val count = synchronized(lock) {
            var n = 0
            for (t in tasks.values.toList()) {
                if (t.state == QueueTaskState.QUEUED || t.state == QueueTaskState.RUNNING) {
                    val wasRunning = t.state == QueueTaskState.RUNNING
                    val stopped = t.copy(
                        state = QueueTaskState.STOPPED,
                        finishedAt = nowMs,
                        progress = null,
                    )
                    tasks[t.id] = stopped
                    if (wasRunning) toCancel.add(t.id)
                    emit(TaskQueueEvent.TaskFinished(stopped))
                    n++
                }
            }
            n
        }
        for (id in toCancel) safeCancelRunner(id)
        return count
    }

    /**
     * Возвращает завершённую/остановленную/отменённую задачу в QUEUED.
     * При [resetAttempts] = true счётчик попыток сбрасывается.
     */
    fun requeue(taskId: String, resetAttempts: Boolean = false, nowMs: Long = clock()): Boolean {
        synchronized(lock) {
            val current = tasks[taskId] ?: return false
            if (current.state == QueueTaskState.QUEUED || current.state == QueueTaskState.RUNNING) return false
            val requeued = current.copy(
                state = QueueTaskState.QUEUED,
                attempts = if (resetAttempts) 0 else current.attempts,
                delayedAt = null,
                startedAt = null,
                finishedAt = null,
                result = null,
                error = null,
                progress = null,
            )
            tasks[taskId] = requeued
            emit(TaskQueueEvent.TaskQueued(requeued))
            pumpLocked(nowMs)
            return true
        }
    }

    /** Удаляет терминальные задачи, на которые никто из оставшихся не ссылается. */
    fun pruneTerminal(includeStopped: Boolean = false): Int = synchronized(lock) {
        val removable = if (includeStopped) {
            setOf(QueueTaskState.DONE, QueueTaskState.ERROR, QueueTaskState.STOPPED, QueueTaskState.CANCELLED)
        } else {
            setOf(QueueTaskState.DONE, QueueTaskState.ERROR, QueueTaskState.CANCELLED)
        }
        // Защищаем не только прямые зависимости активных задач, но и всю
        // транзитивную цепочку (A done ← B done ← C queued), чтобы requeue(B)
        // не падал из-за удалённой зависимости A.
        val protected = HashSet<String>()
        val queue = ArrayDeque<String>()
        tasks.values.filter { it.state !in removable }.forEach {
            if (protected.add(it.id)) queue.add(it.id)
        }
        while (queue.isNotEmpty()) {
            val cur = tasks[queue.removeFirst()] ?: continue
            for (dep in cur.dependsOn) {
                if (tasks.containsKey(dep) && protected.add(dep)) queue.add(dep)
            }
        }
        val toRemove = tasks.values
            .filter { it.state in removable && it.id !in protected }
            .map { it.id }
        for (id in toRemove) tasks.remove(id)
        toRemove.size
    }

    /** Забирает накопленные уведомления о завершении (DONE/ERROR) и очищает буфер. */
    fun drainNotices(): List<TaskCompletionNotice> = synchronized(lock) {
        if (notices.isEmpty()) {
            emptyList()
        } else {
            val out = notices.toList()
            notices.clear()
            out
        }
    }

    fun peekNotices(): List<TaskCompletionNotice> = synchronized(lock) { notices.toList() }

    fun snapshot(): TaskQueueSnapshot = synchronized(lock) {
        TaskQueueSnapshot(
            version = TaskQueueSnapshot.CURRENT_VERSION,
            nextSequence = nextSequence,
            tasks = tasks.values.toList(),
        )
    }

    fun toJson(): JSONObject = snapshot().toJson()

    fun toJsonString(): String = snapshot().toJsonString()

    /**
     * Заменяет состояние содержимым снимка. Задачи, которые в снимке были RUNNING
     * (процесс умер во время выполнения), возвращаются в QUEUED с откатом счётчика
     * попыток, чтобы получить шанс выполниться заново. Уведомления очищаются.
     */
    fun restore(snapshot: TaskQueueSnapshot, nowMs: Long = clock(), autoPump: Boolean = true) {
        synchronized(lock) {
            tasks.clear()
            notices.clear()
            var maxSequence = 0L
            for (raw in snapshot.tasks) {
                if (tasks.containsKey(raw.id)) continue
                if (raw.sequence > maxSequence) maxSequence = raw.sequence
                var t = raw
                if (t.state == QueueTaskState.RUNNING) {
                    t = t.copy(
                        state = QueueTaskState.QUEUED,
                        attempts = (t.attempts - 1).coerceAtLeast(0),
                        startedAt = null,
                        finishedAt = null,
                        progress = null,
                    )
                }
                tasks[t.id] = t
            }
            nextSequence = maxOf(snapshot.nextSequence, maxSequence + 1L, 1L)
            if (autoPump) pumpLocked(nowMs)
        }
    }

    /** Атомарная запись JSON-снимка в файл (через .tmp). */
    fun saveToFile(file: File): Boolean = try {
        val json = toJsonString()
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = if (parent != null) File(parent, file.name + ".tmp") else File(file.name + ".tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(file)) {
            file.writeText(json)
            tmp.delete()
        }
        true
    } catch (_: Exception) {
        false
    }

    /** Хендл запущенной попытки. Устаревший хендл (после retry) завершить задачу не может. */
    inner class TaskHandle internal constructor(
        val taskId: String,
        val attempt: Int,
    ) {
        fun succeed(output: String = ""): Boolean =
            completeInternal(taskId, attempt, TaskResult.Success(output), clock())

        fun fail(error: TaskError): Boolean =
            completeInternal(taskId, attempt, TaskResult.Failure(error), clock())

        fun fail(
            code: String,
            message: String,
            retryable: Boolean = false,
            hint: String? = null,
            details: Map<String, String> = emptyMap(),
        ): Boolean = fail(TaskError(code, message, retryable, hint, details))

        fun progress(text: String): Boolean = synchronized(lock) {
            val current = tasks[taskId] ?: return false
            if (current.state != QueueTaskState.RUNNING) return false
            if (current.attempts != attempt) return false
            tasks[taskId] = current.copy(progress = text)
            emit(TaskQueueEvent.TaskProgress(taskId, text))
            true
        }
    }

    // --- внутренняя логика; все *_Locked вызываются под lock ---

    private fun pumpLocked(nowMs: Long) {
        if (pumping) return
        pumping = true
        try {
            resolveDependenciesLocked(nowMs)
            while (true) {
                val next = selectNextLocked(nowMs) ?: break
                val handle = TaskHandle(next.id, next.attempts)
                emit(TaskQueueEvent.TaskStarted(next))
                try {
                    runner.start(next, handle)
                } catch (e: Exception) {
                    handle.fail(
                        TaskError(
                            code = TaskError.CODE_RUNNER_ERROR,
                            message = e.message ?: e.javaClass.simpleName,
                            retryable = true,
                            hint = "Исключение в TaskRunner.start",
                        ),
                    )
                }
            }
        } finally {
            pumping = false
        }
    }

    private fun selectNextLocked(nowMs: Long): QueueTask? {
        val running = tasks.values.count { it.state == QueueTaskState.RUNNING }
        if (running >= maxParallel) return null
        val candidate = tasks.values
            .filter { it.state == QueueTaskState.QUEUED }
            .filter { it.delayedAt == null || it.delayedAt <= nowMs }
            .filter { t -> t.dependsOn.all { depId -> tasks[depId]?.state == QueueTaskState.DONE } }
            .sortedWith(compareByDescending<QueueTask> { it.priority }.thenBy { it.sequence })
            .firstOrNull() ?: return null
        val started = candidate.copy(
            state = QueueTaskState.RUNNING,
            attempts = candidate.attempts + 1,
            startedAt = nowMs,
            finishedAt = null,
            error = null,
            progress = null,
        )
        tasks[started.id] = started
        return started
    }

    private fun resolveDependenciesLocked(nowMs: Long) {
        var changed = true
        while (changed) {
            changed = false
            for (t in tasks.values.toList()) {
                if (t.state != QueueTaskState.QUEUED || t.dependsOn.isEmpty()) continue
                val failedDepId = t.dependsOn.firstOrNull { depId ->
                    val dep = tasks[depId]
                    dep == null || dep.state == QueueTaskState.ERROR || dep.state == QueueTaskState.CANCELLED
                } ?: continue
                val dep = tasks[failedDepId]
                val err = TaskError(
                    code = TaskError.CODE_DEPENDENCY_FAILED,
                    message = if (dep == null) {
                        "Зависимость '$failedDepId' не найдена"
                    } else {
                        "Зависимость '$failedDepId' завершилась со статусом ${dep.state.wireName}"
                    },
                    retryable = false,
                    hint = if (dep?.state == QueueTaskState.CANCELLED) "Задача-зависимость отменена" else null,
                    details = mapOf("dependency" to failedDepId),
                )
                val failed = t.copy(
                    state = QueueTaskState.ERROR,
                    error = err,
                    finishedAt = nowMs,
                    progress = null,
                )
                tasks[failed.id] = failed
                emit(TaskQueueEvent.TaskFinished(failed))
                addNoticeLocked(failed)
                changed = true
            }
        }
    }

    private fun addNoticeLocked(task: QueueTask) {
        if (task.state != QueueTaskState.DONE && task.state != QueueTaskState.ERROR) return
        notices.add(
            TaskCompletionNotice(
                taskId = task.id,
                title = task.title,
                state = task.state,
                result = task.result,
                error = task.error,
                finishedAt = task.finishedAt ?: clock(),
            ),
        )
    }

    private fun emit(event: TaskQueueEvent) {
        try {
            onEvent?.invoke(event)
        } catch (_: Exception) {
            // Исключение в UI-слушателе не должно оставлять задачу в RUNNING
            // или ломать очередь под lock.
        }
    }

    private fun safeCancelRunner(taskId: String) {
        try {
            runner.cancel(taskId)
        } catch (_: Exception) {
            // Отмена runner'а не должна ломать состояние очереди.
        }
    }

    companion object {
        /**
         * Восстанавливает очередь из JSON-строки. null — невалидный JSON/версия.
         * По умолчанию сразу запускает готовые задачи (autoPump).
         */
        fun fromJsonString(
            raw: String,
            runner: TaskRunner,
            clock: () -> Long = { System.currentTimeMillis() },
            maxParallel: Int = 1,
            retryDelayMs: Long = 0L,
            autoPump: Boolean = true,
        ): TaskQueue? {
            val snap = TaskQueueSnapshot.fromJsonString(raw) ?: return null
            val queue = TaskQueue(runner, clock, maxParallel, retryDelayMs)
            queue.restore(snap, clock(), autoPump)
            return queue
        }

        /** Загружает очередь из файла, сохранённого [TaskQueue.saveToFile]. */
        fun loadFromFile(
            file: File,
            runner: TaskRunner,
            clock: () -> Long = { System.currentTimeMillis() },
            maxParallel: Int = 1,
            retryDelayMs: Long = 0L,
            autoPump: Boolean = true,
        ): TaskQueue? {
            if (!file.isFile) return null
            val raw = try {
                file.readText()
            } catch (_: Exception) {
                return null
            }
            return fromJsonString(raw, runner, clock, maxParallel, retryDelayMs, autoPump)
        }
    }
}

private fun optNullableLong(o: JSONObject, key: String): Long? =
    if (o.has(key) && !o.isNull(key)) o.optLong(key, 0L) else null

private fun optNullableString(o: JSONObject, key: String): String? =
    if (o.has(key) && !o.isNull(key)) o.optString(key, "") else null
