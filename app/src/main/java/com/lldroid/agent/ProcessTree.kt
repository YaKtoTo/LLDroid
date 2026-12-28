package com.lldroid.agent

import android.system.Os
import android.system.OsConstants
import java.io.File

/** PID процесса без зависимости от наличия Process.pid() в compileSdk. */
internal fun Process.pid(): Int = ProcessTree.pidOf(this)

/** Работа с деревом процессов через /proc (для kill и определения PID). */
internal object ProcessTree {
    fun pidOf(process: Process): Int {
        try {
            val value = process.javaClass.getMethod("pid").invoke(process)
            if (value is Number) return value.toInt()
        } catch (_: Throwable) {
        }
        try {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            val value = field.get(process)
            if (value is Number) return value.toInt()
        } catch (_: Throwable) {
        }
        return -1
    }

    private data class ProcStat(val ppid: Int, val startTime: Long)

    fun directChildren(parentPid: Int): Set<Int> {
        val out = HashSet<Int>()
        val entries = runCatching { File("/proc").list() }.getOrNull() ?: return out
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            if (statOf(pid)?.ppid == parentPid) out += pid
        }
        return out
    }

    /** Все потомки rootPid (включая его), сначала сам root. */
    fun descendants(rootPid: Int): List<Int> {
        val entries = runCatching { File("/proc").list() }.getOrNull()
            ?: return listOf(rootPid)
        val stats = HashMap<Int, ProcStat>()
        val childrenByParent = HashMap<Int, MutableList<Int>>()
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            val stat = statOf(pid) ?: continue
            stats[pid] = stat
            childrenByParent.getOrPut(stat.ppid) { ArrayList() }.add(pid)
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

    /** SIGKILL всему дереву, начиная с листьев. Возвращает число процессов. */
    fun killTree(rootPid: Int): Int {
        if (rootPid <= 1) return 0
        val entries = runCatching { File("/proc").list() }.getOrNull()
            ?: return 0
        val stats = HashMap<Int, ProcStat>()
        val childrenByParent = HashMap<Int, MutableList<Int>>()
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            val stat = statOf(pid) ?: continue
            stats[pid] = stat
            childrenByParent.getOrPut(stat.ppid) { ArrayList() }.add(pid)
        }
        if (!stats.containsKey(rootPid)) return 0
        val tree = ArrayList<Pair<Int, Long>>()
        val stack = ArrayDeque<Int>()
        stack.add(rootPid)
        val seen = HashSet<Int>()
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (!seen.add(cur)) continue
            val start = stats[cur]?.startTime ?: continue
            tree += cur to start
            childrenByParent[cur]?.forEach { stack.add(it) }
        }
        var killed = 0
        for ((pid, expectedStart) in tree.asReversed()) {
            if (pid <= 1) continue
            // Re-check start time right before SIGKILL to avoid killing a PID
            // that was reused by an unrelated process after the snapshot.
            val now = statOf(pid) ?: continue
            if (now.startTime != expectedStart) continue
            val ok = runCatching {
                Os.kill(pid, OsConstants.SIGKILL)
                true
            }.getOrDefault(false)
            if (ok) killed++
        }
        return killed
    }

    private fun statOf(pid: Int): ProcStat? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        val close = stat.lastIndexOf(')')
        if (close < 0) return@runCatching null
        val fields = stat.substring(close + 2).split(' ')
        val ppid = fields.getOrNull(1)?.toIntOrNull() ?: return@runCatching null
        val start = fields.getOrNull(19)?.toLongOrNull() ?: 0L
        ProcStat(ppid, start)
    }.getOrNull()
}
