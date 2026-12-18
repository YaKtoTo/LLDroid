package com.lldroid.agent

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Фоновые shell-задачи: запускаются через `shell background=true`,
 * пишут stdout+stderr в файл, переживают возврат из инструмента.
 * Управление — `shell_logs`, `shell_kill`, `shell_jobs`.
 *
 * Процессы живут, пока жив процесс приложения/сервиса (best-effort).
 * Лог и код выхода хранятся в filesDir/shell_jobs и доступны после
 * перезапуска приложения через shell_logs.
 */
object ShellJobs {
    private const val TAG = "LLDroid"
    private val seq = AtomicLong(0)
    private var appCtx: Context? = null
    private val jobs = ConcurrentHashMap<String, Job>()

    private class Job(
        val id: String,
        val command: String,
        val backend: String,
        val logFile: File,
        val metaFile: File,
        val exitFile: File,
        val startedAt: Long,
    ) {
        @Volatile var pid: Int? = null
        @Volatile var process: Process? = null
        @Volatile var thread: Thread? = null
        @Volatile var exitCode: Int? = null
        @Volatile var workerFinished: Boolean = false
        @Volatile var killed: Boolean = false
    }

    /** Прямые дочерние PID текущего процесса (для определения PID задания). */
    private fun directChildren(parentPid: Int): Set<Int> {
        val out = HashSet<Int>()
        val entries = runCatching { File("/proc").list() }.getOrNull() ?: return out
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            val ppid = runCatching {
                val stat = File("/proc/$name/stat").readText()
                val close = stat.lastIndexOf(')')
                if (close < 0) return@runCatching null
                stat.substring(close + 2).split(' ').getOrNull(1)?.toIntOrNull()
            }.getOrNull()
            if (ppid == parentPid) out += pid
        }
        return out
    }

    /** Все потомки rootPid (включая его), по таблице /proc. */
    private fun processTree(rootPid: Int): List<Int> {
        val childrenByParent = HashMap<Int, MutableList<Int>>()
        val entries = runCatching { File("/proc").list() }.getOrNull() ?: return listOf(rootPid)
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            val ppid = runCatching {
                val stat = File("/proc/$name/stat").readText()
                val close = stat.lastIndexOf(')')
                if (close < 0) return@runCatching null
                stat.substring(close + 2).split(' ').getOrNull(1)?.toIntOrNull()
            }.getOrNull() ?: continue
            childrenByParent.getOrPut(ppid) { ArrayList() }.add(pid)
        }
        val out = ArrayList<Int>()
        val stack = ArrayDeque<Int>()
        stack.add(rootPid)
        val seen = HashSet<Int>()
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (!seen.add(cur)) continue
            out += cur
            childrenByParent[cur]?.forEach { stack.add(it) }
        }
        return out
    }

    private fun killTree(rootPid: Int): Int {
        val tree = processTree(rootPid)
        var killed = 0
        // Сначала листья (sleep/bash), затем proot/оболочка.
        for (pid in tree.asReversed()) {
            if (pid <= 1) continue
            val ok = runCatching {
                android.system.Os.kill(pid, android.system.OsConstants.SIGKILL)
                true
            }.getOrDefault(false)
            if (ok) killed++
        }
        return killed
    }

    data class Draft(
        val id: String,
        val command: String,
        val backend: String,
        val logFile: File,
        val logPath: String,
        val startedAt: Long,
    )

    data class StartResult(val ok: Boolean, val info: JobInfo?, val error: String = "")

    data class JobInfo(
        val id: String,
        val command: String,
        val backend: String,
        val logPath: String,
        val startedAt: Long,
        val running: Boolean,
        val exitCode: Int?,
        val killed: Boolean,
        val tracked: Boolean = true,
    )

    fun init(context: Context) {
        appCtx = context.applicationContext
    }

    private fun dir(): File? {
        val ctx = appCtx ?: return null
        return File(ctx.filesDir, "shell_jobs").apply { mkdirs() }
    }

    fun create(command: String, backend: String): Draft? {
        val d = dir() ?: return null
        val id = "job-" + System.currentTimeMillis().toString(36) + "-" + seq.incrementAndGet()
        val started = System.currentTimeMillis()
        val logFile = File(d, "$id.log")
        val meta = JSONObject()
            .put("id", id)
            .put("command", command.take(2000))
            .put("backend", backend)
            .put("startedAt", started)
        runCatching { File(d, "$id.json").writeText(meta.toString()) }
        return Draft(id, command, backend, logFile, logFile.absolutePath, started)
    }

    private fun toJob(draft: Draft): Job {
        val d = draft.logFile.parentFile ?: File(".")
        val job = Job(
            id = draft.id,
            command = draft.command,
            backend = draft.backend,
            logFile = draft.logFile,
            metaFile = File(d, "${draft.id}.json"),
            exitFile = File(d, "${draft.id}.exit"),
            startedAt = draft.startedAt,
        )
        jobs[draft.id] = job
        return job
    }

    /** Запускает внешний процесс с перенаправлением stdout+stderr в лог. */
    fun launchProcess(draft: Draft, builder: ProcessBuilder): StartResult {
        val job = toJob(draft)
        return try {
            builder.redirectErrorStream(true)
            builder.redirectOutput(ProcessBuilder.Redirect.appendTo(job.logFile))
            val before = directChildren(android.os.Process.myPid())
            val proc = builder.start()
            val after = directChildren(android.os.Process.myPid())
            job.pid = (after - before).firstOrNull()
            job.process = proc
            val watcher = Thread({
                var code = 1
                try {
                    code = proc.waitFor()
                } catch (_: Exception) {
                }
                job.exitCode = if (job.killed) 137 else code
                job.workerFinished = true
                writeExit(job)
            }, "lldroid-job-${job.id}")
            watcher.isDaemon = true
            job.thread = watcher
            watcher.start()
            StartResult(true, info(job))
        } catch (e: Exception) {
            job.exitCode = 1
            job.workerFinished = true
            runCatching {
                job.logFile.appendText("background start failed: ${e.message}\n")
            }
            writeExit(job)
            StartResult(false, info(job), "background start failed: ${e.message}")
        }
    }

    /** Запускает задачу в фоновом потоке (Shizuku-бэкенд, без Process). */
    fun launchWorker(draft: Draft, block: (StringBuilder) -> Int): StartResult {
        val job = toJob(draft)
        val t = Thread({
            var code = 1
            try {
                val out = StringBuilder()
                code = block(out)
                runCatching { job.logFile.appendText(out.toString()) }
            } catch (e: Exception) {
                runCatching { job.logFile.appendText("\njob error: ${e.message}\n") }
                code = 1
            }
            job.exitCode = if (job.killed) 137 else code
            job.workerFinished = true
            writeExit(job)
        }, "lldroid-job-${job.id}")
        t.isDaemon = true
        job.thread = t
        t.start()
        return StartResult(true, info(job))
    }

    private fun writeExit(job: Job) {
        val code = job.exitCode ?: 1
        runCatching { job.exitFile.writeText(code.toString()) }
        runCatching {
            val meta = if (job.metaFile.isFile) {
                JSONObject(job.metaFile.readText())
            } else {
                JSONObject()
                    .put("id", job.id)
                    .put("command", job.command)
                    .put("backend", job.backend)
                    .put("startedAt", job.startedAt)
            }
            meta.put("exitCode", code)
                .put("finishedAt", System.currentTimeMillis())
                .put("killed", job.killed)
            job.metaFile.writeText(meta.toString())
        }
        Log.d(TAG, "shell job ${job.id} finished: exit=$code killed=${job.killed}")
    }

    private fun info(job: Job): JobInfo {
        val proc = job.process
        val alive = proc?.isAlive == true ||
            (!job.workerFinished && job.thread?.isAlive == true)
        val exit = job.exitCode ?: proc?.let { p ->
            if (!p.isAlive) runCatching { p.exitValue() }.getOrNull() else null
        }
        return JobInfo(
            id = job.id,
            command = job.command,
            backend = job.backend,
            logPath = job.logFile.absolutePath,
            startedAt = job.startedAt,
            running = alive,
            exitCode = exit,
            killed = job.killed,
        )
    }

    private fun loadUntracked(id: String): JobInfo? {
        val d = dir() ?: return null
        val metaFile = File(d, "$id.json")
        if (!metaFile.isFile) return null
        return try {
            val meta = JSONObject(metaFile.readText())
            val logFile = File(d, "$id.log")
            val exitFile = File(d, "$id.exit")
            val exit = if (exitFile.isFile) exitFile.readText().trim().toIntOrNull() else null
            JobInfo(
                id = id,
                command = meta.optString("command"),
                backend = meta.optString("backend"),
                logPath = logFile.absolutePath,
                startedAt = meta.optLong("startedAt", 0L),
                running = false,
                exitCode = exit,
                killed = meta.optBoolean("killed", false),
                tracked = false,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun status(id: String): JobInfo? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        jobs[trimmed]?.let { return info(it) }
        return loadUntracked(trimmed)
    }

    fun list(): List<JobInfo> {
        val out = jobs.values.map { info(it) }.toMutableList()
        // Подхватываем завершённые задачи прошлых запусков приложения.
        dir()?.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            val id = f.name.removeSuffix(".json")
            if (jobs.containsKey(id)) return@forEach
            loadUntracked(id)?.let { out += it }
        }
        return out.sortedByDescending { it.startedAt }.take(30)
    }

    fun logs(id: String, maxChars: Int = 8000, tailLines: Int? = null): String {
        val job = status(id) ?: return "ERROR: job not found: $id"
        val logFile = File(job.logPath)
        val limit = maxChars.coerceIn(500, 20_000)
        val raw = try {
            if (!logFile.isFile) {
                ""
            } else if (logFile.length() <= limit.toLong()) {
                logFile.readText()
            } else {
                // Хвост файла без чтения всего объёма.
                RandomAccessFile(logFile, "r").use { raf ->
                    val len = limit + 512
                    val start = (raf.length() - len).coerceAtLeast(0L)
                    raf.seek(start)
                    val bytes = ByteArray((raf.length() - start).toInt())
                    raf.readFully(bytes)
                    String(bytes, Charsets.UTF_8)
                }
            }
        } catch (e: Exception) {
            return "ERROR: cannot read job log: ${e.message}"
        }
        val filtered = if (tailLines != null && tailLines > 0) {
            raw.lines().takeLast(tailLines.coerceIn(1, 2000)).joinToString("\n")
        } else {
            raw
        }
        val output = filtered.takeLast(limit)
        val state = when {
            job.running -> "running"
            job.exitCode != null -> "exited (code ${job.exitCode})"
            !job.tracked -> "untracked after app restart"
            else -> "finished"
        }
        val size = if (logFile.isFile) logFile.length() else 0L
        return buildString {
            appendLine("Job ${job.id}: $state")
            appendLine("backend: ${job.backend}")
            appendLine("command: ${job.command.take(300)}")
            appendLine("log: ${job.logPath} ($size bytes)")
            appendLine("--- output (tail) ---")
            append(output.ifBlank { "(empty)" })
        }.trimEnd()
    }

    fun kill(id: String): String {
        val trimmed = id.trim()
        val job = jobs[trimmed]
            ?: return "ERROR: job not found or not tracked after restart: $trimmed"
        val proc = job.process
        if (proc != null && proc.isAlive) {
            job.killed = true
            val pid = job.pid
            // Убиваем всё дерево (PRoot + bash + sleep/сборка), иначе gости
            // остаются жить после destroy() одного proot.
            val killed = if (pid != null) killTree(pid) else 0
            runCatching { proc.destroyForcibly() }
            return if (killed > 0) {
                "Killed job ${job.id} ($killed processes)"
            } else {
                "Killed job ${job.id}"
            }
        }
        if (job.thread?.isAlive == true && !job.workerFinished) {
            job.killed = true
            // Поток Shizuku-вызова нельзя прервать, но выход будет помечен 137.
            return "Marked job ${job.id} as cancelled; it will stop after the current call returns"
        }
        return "Job ${job.id} is not running (exit=${job.exitCode})"
    }
}
