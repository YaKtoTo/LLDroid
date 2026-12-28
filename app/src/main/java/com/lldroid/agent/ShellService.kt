package com.lldroid.agent

import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * UserService для Shizuku: живёт в процессе с UID shell (или root),
 * выполняет команды по запросу приложения.
 */
class ShellService : IShellService.Stub() {

    private val lock = ReentrantLock()

    @Volatile
    private var current: Process? = null

    override fun destroy() {
        current?.destroyForcibly()
        System.exit(0)
    }

    override fun exit() {
        current?.destroyForcibly()
        System.exit(0)
    }

    private fun formatResult(code: Int, out: CharSequence, err: CharSequence): String =
        "$code\n${out.length}\n$out$err"

    override fun exec(command: String, workDir: String?, timeoutMs: Int): String {
        if (!lock.tryLock()) return formatResult(125, "", "busy")
        return try {
            val pb = ProcessBuilder("sh", "-c", command)
            if (!workDir.isNullOrBlank()) pb.directory(File(workDir))
            val proc = pb.redirectErrorStream(false).start()
            current = proc
            val cap = 64 * 1024
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread {
                try {
                    proc.inputStream.bufferedReader().forEachLine {
                        if (out.length < cap) out.appendLine(it)
                    }
                } catch (_: Exception) {
                }
            }
            val t2 = Thread {
                try {
                    proc.errorStream.bufferedReader().forEachLine {
                        if (err.length < cap) err.appendLine(it)
                    }
                } catch (_: Exception) {
                }
            }
            t1.start()
            t2.start()
            val ok = proc.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!ok) {
                runCatching { ProcessTree.killTree(proc.pid().toInt()) }
                proc.destroyForcibly()
                t1.join(1000)
                t2.join(1000)
                return formatResult(124, out, "timed out after ${timeoutMs}ms")
            }
            t1.join(1000)
            t2.join(1000)
            formatResult(proc.exitValue(), out, err)
        } catch (e: Exception) {
            formatResult(1, "", e.message ?: e.javaClass.simpleName)
        } finally {
            current = null
            lock.unlock()
        }
    }

    override fun execStream(
        command: String,
        workDir: String?,
        timeoutMs: Int,
        cb: IExecCallback?,
    ): Int {
        if (!lock.tryLock()) return 125
        return try {
            val pb = ProcessBuilder("sh", "-c", command)
            if (!workDir.isNullOrBlank()) pb.directory(File(workDir))
            val proc = pb.redirectErrorStream(false).start()
            current = proc

            fun drain(stream: java.io.InputStream, stderr: Boolean): Thread = Thread {
                try {
                    stream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(4096)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read <= 0) break
                            try {
                                cb?.onOutput(String(buffer, 0, read), stderr)
                            } catch (_: Throwable) {
                                // App died or callback failed; keep draining.
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            val t1 = drain(proc.inputStream, false)
            val t2 = drain(proc.errorStream, true)
            t1.start()
            t2.start()
            val finished = proc.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { ProcessTree.killTree(proc.pid().toInt()) }
                proc.destroyForcibly()
                t1.join(1000)
                t2.join(1000)
                try {
                    cb?.onOutput("\ntimed out after ${timeoutMs}ms\n", true)
                } catch (_: Throwable) {
                }
                return 124
            }
            t1.join(1500)
            t2.join(1500)
            proc.exitValue()
        } catch (e: Throwable) {
            try {
                cb?.onOutput("\nexec error: ${e.message}\n", true)
            } catch (_: Throwable) {
            }
            1
        } finally {
            current = null
            lock.unlock()
        }
    }

    override fun cancel() {
        current?.destroyForcibly()
    }
}
