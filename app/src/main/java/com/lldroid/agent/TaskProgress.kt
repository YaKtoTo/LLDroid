package com.lldroid.agent

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/** Статус шага чек-листа задачи. */
enum class TodoStatus {
    PENDING,
    ACTIVE,
    DONE,
    FAILED,
    ;

    val wireName: String get() = name.lowercase(Locale.US)

    companion object {
        /**
         * Канонические имена — pending/active/done/failed. Распространённые
         * варианты моделей (in_progress/completed/error) нормализуются.
         * null — статус не распознан.
         */
        fun fromWire(raw: String?): TodoStatus? = when (raw?.trim()?.lowercase(Locale.US)) {
            "pending" -> PENDING
            "active", "in_progress", "in-progress" -> ACTIVE
            "done", "completed", "complete" -> DONE
            "failed", "error" -> FAILED
            else -> null
        }
    }
}

@Immutable
data class TodoStep(
    val id: String,
    val title: String,
    val status: TodoStatus = TodoStatus.PENDING,
)

/**
 * Состояние todo-карточки выполнения задачи.
 *
 * [startedAtMs] и [finishedAtMs] — метки времени run; пока run идёт
 * (finishedAtMs == 0), прошедшее время считается от [startedAtMs] до nowMs.
 */
@Immutable
data class TaskProgress(
    val steps: List<TodoStep> = emptyList(),
    val running: Boolean = false,
    val startedAtMs: Long = 0L,
    val finishedAtMs: Long = 0L,
    val runFailed: Boolean = false,
) {
    val total: Int get() = steps.size

    val doneCount: Int get() = steps.count { it.status == TodoStatus.DONE }

    val failedCount: Int get() = steps.count { it.status == TodoStatus.FAILED }

    val activeStep: TodoStep? get() = steps.firstOrNull { it.status == TodoStatus.ACTIVE }

    /** Доля выполненных шагов 0f..1f для прогресс-бара. */
    val progress: Float
        get() = if (steps.isEmpty()) 0f else doneCount.toFloat() / steps.size.toFloat()

    val allDone: Boolean get() = steps.isNotEmpty() && doneCount == steps.size

    val hasSteps: Boolean get() = steps.isNotEmpty()

    /**
     * Следующий шаг для подписи «Следом: …»: первый pending после текущего
     * active, иначе первый pending. null — следующих шагов нет.
     */
    val nextStep: TodoStep?
        get() {
            val activeIndex = steps.indexOfFirst { it.status == TodoStatus.ACTIVE }
            if (activeIndex >= 0) {
                for (i in activeIndex + 1 until steps.size) {
                    if (steps[i].status == TodoStatus.PENDING) return steps[i]
                }
            }
            return steps.firstOrNull { it.status == TodoStatus.PENDING }
        }

    /** Прошедшее время в мс; после завершения run таймер заморожен. */
    fun elapsedMs(nowMs: Long): Long {
        if (startedAtMs <= 0L) return 0L
        val end = if (finishedAtMs > 0L) finishedAtMs else nowMs
        return (end - startedAtMs).coerceAtLeast(0L)
    }

    fun formattedElapsed(nowMs: Long): String = formatTaskElapsed(elapsedMs(nowMs))
}

/** Форматирует длительность как M:SS или H:MM:SS. */
fun formatTaskElapsed(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

data class TodoWriteError(
    val code: String,
    val reason: String,
    val hint: String,
    val retryable: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ok", false)
        .put(
            "error",
            JSONObject()
                .put("code", code)
                .put("reason", reason)
                .put("hint", hint)
                .put("retryable", retryable),
        )
}

sealed interface TodoWriteResult {
    data class Success(val steps: List<TodoStep>) : TodoWriteResult

    data class Failure(val error: TodoWriteError) : TodoWriteResult
}

/**
 * Парсер/сериализация инструмента `todo_write`.
 *
 * Формат входа:
 * {"todos":[{"id":"1","title":"Открыть настройки","status":"active"}]}
 * (также принимаются массив шагов в корне, поле content/text вместо title).
 */
object TodoWrite {
    const val MAX_STEPS = 20
    const val MAX_TITLE_LENGTH = 200
    const val MAX_ID_LENGTH = 64

    fun parse(raw: String): TodoWriteResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return failure(
                "EMPTY_INPUT",
                "todo_write: пустой ввод.",
                "Передайте JSON {\"todos\":[{\"id\",\"title\",\"status\"}]}.",
            )
        }
        val parsed: Any? = try {
            JSONTokener(trimmed).nextValue()
        } catch (e: Exception) {
            return failure(
                "INVALID_JSON",
                "todo_write: некорректный JSON (${e.message ?: "parse error"}).",
                "Проверьте кавычки и запятые; пример: {\"todos\":[{\"id\":\"1\",\"title\":\"Шаг\",\"status\":\"pending\"}]}.",
            )
        }
        return when (parsed) {
            is JSONArray -> parseArray(parsed)
            is JSONObject -> {
                val array = parsed.optJSONArray("todos") ?: parsed.optJSONArray("steps")
                if (array == null) {
                    failure(
                        "INVALID_TODOS",
                        "todo_write: нет массива todos.",
                        "Передайте {\"todos\":[...]} со списком шагов.",
                    )
                } else {
                    parseArray(array)
                }
            }
            else -> failure(
                "INVALID_JSON",
                "todo_write: корень должен быть объектом или массивом.",
                "Передайте {\"todos\":[...]}.",
            )
        }
    }

    fun parse(obj: JSONObject): TodoWriteResult {
        val array = obj.optJSONArray("todos") ?: obj.optJSONArray("steps")
        if (array == null) {
            return failure(
                "INVALID_TODOS",
                "todo_write: нет массива todos.",
                "Передайте {\"todos\":[...]} со списком шагов.",
            )
        }
        return parseArray(array)
    }

    private fun parseArray(array: JSONArray): TodoWriteResult {
        if (array.length() == 0) {
            return failure(
                "EMPTY_TODOS",
                "todo_write: список шагов пуст.",
                "Передайте от 1 до $MAX_STEPS шагов; для нового run чек-лист сбрасывается сам.",
            )
        }
        if (array.length() > MAX_STEPS) {
            return failure(
                "TOO_MANY_STEPS",
                "todo_write: шагов ${array.length()}, максимум $MAX_STEPS.",
                "Сократите план до $MAX_STEPS шагов или сгруппируйте мелкие действия.",
            )
        }
        val steps = ArrayList<TodoStep>(array.length())
        val ids = HashSet<String>()
        var activeCount = 0
        for (i in 0 until array.length()) {
            val n = i + 1
            val o = array.optJSONObject(i)
                ?: return failure(
                    "INVALID_STEP",
                    "todo_write: шаг $n не является объектом.",
                    "Каждый шаг — {\"id\":\"...\",\"title\":\"...\",\"status\":\"pending\"}.",
                )
            val id = field(o, "id") ?: return failure(
                "MISSING_ID",
                "todo_write: у шага $n нет id.",
                "Укажите уникальный строковый id для каждого шага.",
            )
            if (id.length > MAX_ID_LENGTH) {
                return failure(
                    "ID_TOO_LONG",
                    "todo_write: id шага $n длиннее $MAX_ID_LENGTH символов.",
                    "Используйте короткие id вроде \"1\", \"2\", \"3\".",
                )
            }
            if (!ids.add(id)) {
                return failure(
                    "DUPLICATE_ID",
                    "todo_write: id \"$id\" повторяется (шаг $n).",
                    "Все id должны быть уникальными.",
                )
            }
            val title = field(o, "title") ?: field(o, "content") ?: field(o, "text")
                ?: return failure(
                    "MISSING_TITLE",
                    "todo_write: у шага $n нет title.",
                    "Добавьте короткое описание шага в поле title.",
                )
            if (title.length > MAX_TITLE_LENGTH) {
                return failure(
                    "TITLE_TOO_LONG",
                    "todo_write: title шага $n длиннее $MAX_TITLE_LENGTH символов.",
                    "Сократите формулировку шага.",
                )
            }
            val rawStatus = field(o, "status")
            val status = if (rawStatus == null) {
                TodoStatus.PENDING
            } else {
                TodoStatus.fromWire(rawStatus) ?: return failure(
                    "INVALID_STATUS",
                    "todo_write: у шага $n недопустимый статус \"$rawStatus\".",
                    "Используйте pending, active, done или failed.",
                )
            }
            if (status == TodoStatus.ACTIVE) {
                activeCount++
                if (activeCount > 1) {
                    return failure(
                        "MULTIPLE_ACTIVE",
                        "todo_write: активным может быть только один шаг.",
                        "Оставьте status=\"active\" у текущего шага, остальные — pending/done/failed.",
                    )
                }
            }
            steps += TodoStep(id = id, title = title, status = status)
        }
        return TodoWriteResult.Success(steps)
    }

    private fun field(o: JSONObject, key: String): String? {
        if (!o.has(key) || o.isNull(key)) return null
        val value = o.opt(key) ?: return null
        return value.toString().trim().ifEmpty { null }
    }

    private fun failure(code: String, reason: String, hint: String): TodoWriteResult.Failure =
        TodoWriteResult.Failure(TodoWriteError(code, reason, hint))

    fun serialize(steps: List<TodoStep>): JSONObject {
        val array = JSONArray()
        steps.forEach { step ->
            array.put(
                JSONObject()
                    .put("id", step.id)
                    .put("title", step.title)
                    .put("status", step.status.wireName),
            )
        }
        return JSONObject().put("todos", array)
    }

    fun serializeJson(steps: List<TodoStep>): String = serialize(steps).toString()

    fun successJson(steps: List<TodoStep>): JSONObject {
        val progress = TaskProgress(steps = steps)
        return JSONObject()
            .put("ok", true)
            .put("total", progress.total)
            .put("done", progress.doneCount)
            .put("failed", progress.failedCount)
            .put("active", progress.activeStep?.id ?: JSONObject.NULL)
            .put("next", progress.nextStep?.title ?: JSONObject.NULL)
            .put("todos", serialize(steps).getJSONArray("todos"))
    }

    fun errorMessage(error: TodoWriteError): String = error.toJson().toString()

    /**
     * Идемпотентно меняет статус шага с данным id. Повторный вызов с тем же
     * статусом возвращает тот же экземпляр списка. Перевод в ACTIVE снимает
     * ACTIVE с предыдущего активного шага (активен всегда не более одного).
     */
    fun updateStatus(steps: List<TodoStep>, id: String, status: TodoStatus): List<TodoStep> {
        val index = steps.indexOfFirst { it.id == id }
        if (index < 0) return steps
        if (steps[index].status == status) return steps
        var changed = false
        val out = steps.mapIndexed { i, step ->
            if (i == index) {
                changed = true
                step.copy(status = status)
            } else if (status == TodoStatus.ACTIVE && step.status == TodoStatus.ACTIVE) {
                changed = true
                step.copy(status = TodoStatus.PENDING)
            } else {
                step
            }
        }
        return if (changed) out else steps
    }
}

/** События run/агента для чистого reducer прогресса задачи. */
sealed interface TaskProgressEvent {
    /** Начался новый run: таймер стартует, чек-лист очищается. */
    data class RunStarted(val atMs: Long) : TaskProgressEvent

    /** Модель/агент прислала новый чек-лист (уже провалидированный). */
    data class TodosUpdated(val steps: List<TodoStep>, val atMs: Long) : TaskProgressEvent

    /** Сырой JSON вызова todo_write; ошибка парсинга состояние не меняет. */
    data class TodoWriteEvent(val rawJson: String, val atMs: Long) : TaskProgressEvent

    /** Идемпотентная смена статуса одного шага по id. */
    data class StepStatusChanged(
        val id: String,
        val status: TodoStatus,
        val atMs: Long,
    ) : TaskProgressEvent

    /** Run завершён: таймер замораживается, active становится done/failed. */
    data class RunFinished(val atMs: Long, val failed: Boolean = false) : TaskProgressEvent

    /** Сброс состояния (новый чат/закрытие). */
    data object Reset : TaskProgressEvent
}

/** Чистый reducer событий агента для [TaskProgress] (тестируется на JVM). */
object TaskProgressReducer {
    fun reduce(current: TaskProgress, event: TaskProgressEvent): TaskProgress {
        return when (event) {
            is TaskProgressEvent.RunStarted -> {
                val at = event.atMs.coerceAtLeast(0L)
                if (current.running && current.startedAtMs == at) {
                    current
                } else {
                    TaskProgress(running = true, startedAtMs = at)
                }
            }

            is TaskProgressEvent.TodosUpdated -> {
                withSteps(current, event.steps, event.atMs)
            }

            is TaskProgressEvent.TodoWriteEvent -> {
                when (val result = TodoWrite.parse(event.rawJson)) {
                    is TodoWriteResult.Success ->
                        withSteps(current, result.steps, event.atMs)
                    is TodoWriteResult.Failure -> current
                }
            }

            is TaskProgressEvent.StepStatusChanged -> {
                val updated = TodoWrite.updateStatus(current.steps, event.id, event.status)
                withSteps(current, updated, event.atMs)
            }

            is TaskProgressEvent.RunFinished -> {
                val at = event.atMs.coerceAtLeast(0L)
                if (!current.running && current.finishedAtMs > 0L) {
                    current
                } else {
                    val start = current.startedAtMs.takeIf { it > 0L }
                    val end = at.coerceAtLeast(start ?: at)
                    val terminal = if (event.failed) TodoStatus.FAILED else TodoStatus.DONE
                    val hasActive = current.steps.any { it.status == TodoStatus.ACTIVE }
                    val steps = if (hasActive) {
                        current.steps.map {
                            if (it.status == TodoStatus.ACTIVE) {
                                it.copy(status = terminal)
                            } else {
                                it
                            }
                        }
                    } else {
                        current.steps
                    }
                    val next = current.copy(
                        steps = steps,
                        running = false,
                        startedAtMs = start ?: end,
                        finishedAtMs = end,
                        runFailed = event.failed,
                    )
                    if (next == current) current else next
                }
            }

            TaskProgressEvent.Reset -> {
                val empty = TaskProgress()
                if (empty == current) current else empty
            }
        }
    }

    private fun withSteps(
        current: TaskProgress,
        steps: List<TodoStep>,
        atMs: Long,
    ): TaskProgress {
        if (steps == current.steps) return current
        val alreadyFinished = !current.running && current.finishedAtMs > 0L
        val at = atMs.coerceAtLeast(0L)
        val next = current.copy(
            steps = steps,
            running = if (alreadyFinished) false else true,
            startedAtMs = current.startedAtMs.takeIf { it > 0L } ?: at,
            finishedAtMs = if (alreadyFinished) current.finishedAtMs else 0L,
        )
        return if (next == current) current else next
    }
}

fun TaskProgress.reduce(event: TaskProgressEvent): TaskProgress =
    TaskProgressReducer.reduce(this, event)
