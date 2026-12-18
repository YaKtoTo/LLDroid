package com.lldroid.agent

import android.system.Os
import android.system.OsConstants
import java.io.File

/** Работа с деревом процессов через /proc (для kill и определения PID). */
internal object ProcessTree {
    fun directChildren(parentPid: Int): Set<Int> {
        val out = HashSet<Int>()
        val entries = runCatching { File("/proc").list() }.getOrNull() ?: return out
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            if (ppidOf(pid) == parentPid) out += pid
        }
        return out
    }

    /** Все потомки rootPid (включая его), сначала сам root. */
    fun descendants(rootPid: Int): List<Int> {
        val childrenByParent = HashMap<Int, MutableList<Int>>()
        val entries = runCatching { File("/proc").list() }.getOrNull() ?: return listOf(rootPid)
        for (name in entries) {
            val pid = name.toIntOrNull() ?: continue
            val ppid = ppidOf(pid) ?: continue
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

    /** SIGKILL всему дереву, начиная с листьев. Возвращает число процессов. */
    fun killTree(rootPid: Int): Int {
        val tree = descendants(rootPid)
        var killed = 0
        for (pid in tree.asReversed()) {
            if (pid <= 1) continue
            val ok = runCatching {
                Os.kill(pid, OsConstants.SIGKILL)
                true
            }.getOrDefault(false)
            if (ok) killed++
        }
        return killed
    }

    private fun ppidOf(pid: Int): Int? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        val close = stat.lastIndexOf(')')
        if (close < 0) return@runCatching null
        stat.substring(close + 2).split(' ').getOrNull(1)?.toIntOrNull()
    }.getOrNull()
}
