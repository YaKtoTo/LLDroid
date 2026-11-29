package com.lldroid.agent

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * UserService для Shizuku: живёт в процессе с UID shell (или root),
 * выполняет команды по запросу приложения.
 */
class ShellService : IShellService.Stub() {

    override fun destroy() {
        System.exit(0)
    }

    override fun exit() {
        System.exit(0)
    }

    override fun exec(command: String, workDir: String?, timeoutMs: Int): String {
        return try {
            val pb = ProcessBuilder("sh", "-c", command)
            if (!workDir.isNullOrBlank()) pb.directory(File(workDir))
            val proc = pb.redirectErrorStream(false).start()
            val cap = 64 * 1024
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { try { proc.inputStream.bufferedReader().forEachLine { if (out.length < cap) out.appendLine(it) } } catch (_: Exception) {} }
            val t2 = Thread { try { proc.errorStream.bufferedReader().forEachLine { if (err.length < cap) err.appendLine(it) } } catch (_: Exception) {} }
            t1.start(); t2.start()
            val ok = proc.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!ok) {
                proc.destroyForcibly()
                return "124\n${out}\n<<<ERR>>>\ntimed out after ${timeoutMs}ms"
            }
            t1.join(1000); t2.join(1000)
            "${proc.exitValue()}\n${out}\n<<<ERR>>>\n${err}"
        } catch (e: Exception) {
            "1\n\n<<<ERR>>>\n${e.message}"
        }
    }
}
