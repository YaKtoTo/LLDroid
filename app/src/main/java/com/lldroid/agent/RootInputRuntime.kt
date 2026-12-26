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

    fun enabled(): Boolean = runCatching {
        SettingsManager.useRoot && SettingsManager.useRootInput
    }.getOrDefault(false)

    private fun run(block: () -> Boolean, callback: (Boolean) -> Unit) {
        executor.execute {
            val ok = try {
                block()
            } catch (_: Exception) {
                false
            }
            callback(ok)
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
        backend.healthcheck()
    } catch (_: Exception) {
        false
    }

    fun close() {
        runCatching { backend.close() }
    }
}
