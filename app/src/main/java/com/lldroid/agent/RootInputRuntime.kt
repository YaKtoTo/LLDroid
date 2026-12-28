package com.lldroid.agent

import java.util.concurrent.Executors

/**
 * Runtime-обвязка [RootInputBackend]: отдельный постоянный `su`-процесс для
 * инжекта жестов/клавиш, независимый от Accessibility (но включается только
 * при включённых Root и Root input в настройках).
 */
object RootInputRuntime {
    private val backend: RootInputBackend by lazy {
        RootInputBackend(SuRootInputProcessFactory)
    }
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lldroid-root-input").apply { isDaemon = true }
    }

    @Volatile
    private var closed: Boolean = false

    fun enabled(): Boolean = runCatching {
        SettingsManager.useRoot && SettingsManager.useRootInput
    }.getOrDefault(false)

    /** Explicitly re-enable command dispatch after [close]. */
    fun reopen() {
        closed = false
        executor.execute { runCatching { backend.start() } }
    }

    private fun run(block: () -> Boolean, callback: (Boolean) -> Unit) {
        if (closed) {
            callback(false)
            return
        }
        try {
            executor.execute {
                if (closed) {
                    callback(false)
                    return@execute
                }
                val ok = try {
                    block()
                } catch (_: Exception) {
                    false
                }
                callback(ok)
            }
        } catch (_: Exception) {
            callback(false)
        }
    }

    fun tap(x: Int, y: Int, callback: (Boolean) -> Unit) =
        run({ backend.tap(x, y).ok }, callback)

    fun longPress(x: Int, y: Int, durationMs: Long, callback: (Boolean) -> Unit) =
        run({ backend.longPress(x, y, durationMs).ok }, callback)

    fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        callback: (Boolean) -> Unit,
    ) = run({ backend.swipe(x1, y1, x2, y2, durationMs).ok }, callback)

    fun key(name: String, callback: (Boolean) -> Unit) =
        run({ backend.key(name).ok }, callback)

    fun healthcheck(): Boolean = try {
        if (closed) false else backend.healthcheck()
    } catch (_: Exception) {
        false
    }

    /** Serializes close with queued commands so they cannot revive a su shell. */
    fun close() {
        closed = true
        try {
            executor.execute {
                runCatching { backend.close() }
            }
        } catch (_: Exception) {
        }
    }
}
