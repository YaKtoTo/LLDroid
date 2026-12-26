package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private fun extractMarker(script: String): String? =
    Regex("""__LLDROID_INPUT_DONE__[A-Za-z0-9_]+""").find(script)?.value

class RootInputTest {
    private class FakeRootInputProcess(
        private val handler: (FakeRootInputProcess, String) -> Unit,
    ) : RootInputProcess {
        private val stdoutPipe = PipedOutputStream()
        private val stdout = PipedInputStream(stdoutPipe, 64 * 1024)
        private val stdin = PipedInputStream(64 * 1024)
        private val stdinWriter = PipedOutputStream(stdin)
        private val stdinReader = BufferedReader(InputStreamReader(stdin, Charsets.UTF_8))

        val received = CopyOnWriteArrayList<String>()
        @Volatile private var alive = true
        @Volatile var destroyed = false
        @Volatile private var exitCodeValue = 0

        init {
            Thread({
                try {
                    while (alive) {
                        val body = stdinReader.readLine() ?: break
                        val printfLine = stdinReader.readLine() ?: break
                        val script = body + "\n" + printfLine
                        received += script
                        handler(this, script)
                    }
                } catch (_: Exception) {
                }
            }, "fake-root-input-worker").apply {
                isDaemon = true
                start()
            }
        }

        fun sendRaw(text: String) {
            try {
                stdoutPipe.write(text.toByteArray(Charsets.UTF_8))
                stdoutPipe.flush()
            } catch (_: Exception) {
            }
        }

        fun respondToScript(script: String, output: String, exitCode: Int) {
            val marker = extractMarker(script) ?: return
            sendRaw(output + "\n" + marker + ":" + exitCode + "\n")
        }

        fun kill(code: Int = 1) {
            exitCodeValue = code
            alive = false
            runCatching { stdoutPipe.close() }
        }

        override fun inputStream(): InputStream = stdout
        override fun outputStream(): OutputStream = stdinWriter
        override fun isAlive(): Boolean = alive
        override fun destroyForcibly() {
            destroyed = true
            alive = false
            // Сначала закрываем пишущую сторону stdin и stdout-пайпы, чтобы
            // разблокировать поток чтения; BufferedReader.close() на занятом
            // readLine() сам бы ждал лок и давал дедлок.
            runCatching { stdinWriter.close() }
            runCatching { stdin.close() }
            runCatching { stdoutPipe.close() }
            runCatching { stdout.close() }
        }

        override fun waitFor(timeoutMs: Long): Boolean = !alive
        override fun exitValue(): Int = exitCodeValue
    }

    private class FakeFactory(
        private val handler: (FakeRootInputProcess, String) -> Unit,
    ) : RootInputProcessFactory {
        val processes = CopyOnWriteArrayList<FakeRootInputProcess>()
        override fun start(): RootInputProcess {
            val process = FakeRootInputProcess(handler)
            processes += process
            return process
        }
    }

    private fun okHandler(): (FakeRootInputProcess, String) -> Unit =
        { process, script -> process.respondToScript(script, "", 0) }

    private fun body(script: String): String = script.substringBefore('\n')

    @Test
    fun buildsTapSwipeLongPressAndKeyCommands() {
        assertEquals("input tap 100 200", RootInputCommands.tap(100, 200))
        assertEquals(
            "input swipe 10 20 30 40 500",
            RootInputCommands.swipe(10, 20, 30, 40, 500),
        )
        assertEquals("input swipe 50 60 50 60 700", RootInputCommands.longPress(50, 60, 700))
        assertEquals("input swipe 0 0 1 1 1", RootInputCommands.swipe(0, 0, 1, 1, 0))
        assertEquals("input keyevent 3", RootInputCommands.keyEvent(3))
        assertEquals("input keyevent --longpress 3", RootInputCommands.keyEvent(3, true))
        assertEquals(
            "input keyevent KEYCODE_HOME",
            RootInputCommands.keyEvent("keycode_home"),
        )
        assertEquals(
            "input keyevent --longpress KEYCODE_ENTER",
            RootInputCommands.keyEvent("KEYCODE_ENTER", true),
        )
        assertThrows(IllegalArgumentException::class.java) { RootInputCommands.tap(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) {
            RootInputCommands.swipe(0, 0, -1, 1, 100)
        }
        assertThrows(IllegalArgumentException::class.java) { RootInputCommands.keyEvent(0) }
        assertThrows(IllegalArgumentException::class.java) {
            RootInputCommands.keyEvent("KEYCODE_HOME; rm -rf /")
        }
    }

    @Test
    fun textEscapingHandlesQuotesSpacesAndPercentMarker() {
        assertEquals(listOf("input text 'hello world'"), RootInputCommands.text("hello world"))
        assertEquals(
            listOf("input text 'it'\\''s ok'"),
            RootInputCommands.text("it's ok"),
        )
        // Литерал `%s` не должен попадать в один аргумент input text.
        val percent = RootInputCommands.text("100%s")
        assertEquals(
            listOf("input text '100'", "input text '%'", "input text 's'"),
            percent,
        )
        assertTrue(percent.none { it.substringAfter("input text ").contains("%s") })

        assertEquals(
            listOf(
                "input text 'a'",
                "input keyevent KEYCODE_ENTER",
                "input text 'b'",
                "input keyevent KEYCODE_TAB",
                "input text 'c'",
            ),
            RootInputCommands.text("a\nb\tc"),
        )
        assertEquals(
            listOf("input text 'a'", "input keyevent KEYCODE_ENTER", "input text 'b'"),
            RootInputCommands.text("a\r\nb"),
        )
        assertTrue(RootInputCommands.text("").isEmpty())
        assertNull(RootInputCommands.textScript(""))
        assertEquals("input tap 1 2", RootInputCommands.tap(1, 2))
    }

    @Test
    fun textUnicodeUsesBase64Decoding() {
        val commands = RootInputCommands.text("Привет")
        assertEquals(1, commands.size)
        val cmd = commands.single()
        assertTrue(cmd.startsWith("input text \"\$(printf '%s' '"))
        assertTrue(cmd.endsWith("' | base64 -d)\""))
        val b64 = Regex("""printf '%s' '([^']+)' \| base64 -d""").find(cmd)!!.groupValues[1]
        assertEquals("Привет", String(Base64.getDecoder().decode(b64), Charsets.UTF_8))

        val mixed = RootInputCommands.text("Hi мир\nок")
        assertEquals(3, mixed.size)
        assertTrue(mixed[0].contains("base64 -d"))
        assertEquals("input keyevent KEYCODE_ENTER", mixed[1])
        assertTrue(mixed[2].contains("base64 -d"))
    }

    @Test
    fun protocolWrapsCommandsAndParsesMarker() {
        val script = RootInputProtocol.buildScriptLine(listOf("input tap 1 2"), "M")
        assertTrue(script.contains("{ input tap 1 2; } 2>&1"))
        assertTrue(script.contains("printf '\\nM:%s\\n' \"\$?\""))
        assertTrue(RootInputProtocol.buildScriptLine(emptyList(), "M").contains("{ true; }"))

        val hit = RootInputProtocol.findMarker("ok\nM:0\n", "M")
        assertNotNull(hit)
        assertEquals("ok", hit!!.output)
        assertEquals(0, hit.exitCode)
        assertEquals(7, hit.endIndex)

        assertNull(RootInputProtocol.findMarker("M", "M"))
        assertNull(RootInputProtocol.findMarker("x\nM:0", "M"))
        val malformed = RootInputProtocol.findMarker("x\nM:abc\n", "M")
        assertNotNull(malformed)
        assertNull(malformed!!.exitCode)
        assertEquals("abc", malformed.rawExit)

        val second = RootInputProtocol.findMarker("M:0\nM:1\n", "M")
        assertEquals(0, second!!.exitCode)
        assertEquals(4, second.endIndex)
        val skipped = RootInputProtocol.findMarker("MX\nM:2\n", "M")
        assertEquals(2, skipped!!.exitCode)
        assertEquals("MX", skipped.output)
    }

    @Test
    fun errorParsingDetectsInputErrorsAndExitCodes() {
        assertTrue(RootInputProtocol.classify("", 0).ok)
        assertTrue(RootInputProtocol.classify("ok", 0).ok)

        val errorWithZeroExit = RootInputProtocol.classify(
            "Error: Invalid arguments for command: tap",
            0,
        )
        assertFalse(errorWithZeroExit.ok)
        assertTrue(errorWithZeroExit.error.contains("Error:"))
        assertEquals(0, errorWithZeroExit.exitCode)

        val exception = RootInputProtocol.classify(
            "Exception occurred while executing 'input':",
            1,
        )
        assertFalse(exception.ok)
        assertTrue(exception.error.contains("Exception occurred"))

        val exitOnly = RootInputProtocol.classify("something broke", 2)
        assertFalse(exitOnly.ok)
        assertEquals(2, exitOnly.exitCode)
        assertTrue(exitOnly.error.contains("exit code 2"))

        val emptyExit = RootInputProtocol.classify("", 3)
        assertFalse(emptyExit.ok)
        assertEquals("exit code 3", emptyExit.error)

        val malformed = RootInputProtocol.classify("", null)
        assertFalse(malformed.ok)
        assertEquals("malformed exit marker", malformed.error)
    }

    @Test
    fun backendExecutesTapAndReusesProcess() {
        val factory = FakeFactory(okHandler())
        val backend = RootInputBackend(factory)
        try {
            val first = backend.tap(10, 20)
            assertTrue(first.ok)
            assertTrue(first.restarted)
            assertEquals(0, first.exitCode)
            assertEquals(RootInputBackend.State.READY, backend.state())
            assertEquals(1, factory.processes.size)
            val firstScript = factory.processes[0].received.single()
            assertTrue(body(firstScript).contains("input tap 10 20"))
            assertTrue(firstScript.contains("} 2>&1"))

            val second = backend.tap(30, 40)
            assertTrue(second.ok)
            assertFalse(second.restarted)
            assertEquals(1, factory.processes.size)
            assertEquals(2, factory.processes[0].received.size)
            assertTrue(body(factory.processes[0].received[1]).contains("input tap 30 40"))
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendTextSendsMultipleCommandsInOneScript() {
        val factory = FakeFactory(okHandler())
        val backend = RootInputBackend(factory)
        try {
            val result = backend.text("hi\nyou")
            assertTrue(result.ok)
            val sent = body(factory.processes.single().received.single())
            assertTrue(sent.contains("input text 'hi' "))
            assertTrue(sent.contains(" && input keyevent KEYCODE_ENTER && "))
            assertTrue(sent.contains("input text 'you'"))
            assertTrue(backend.text("").ok)
            assertEquals(1, factory.processes.single().received.size)
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendReportsInputErrorFromFakeShell() {
        val factory = FakeFactory { process, script ->
            process.respondToScript(
                script,
                "Error: Invalid arguments for command: tap\n",
                0,
            )
        }
        val backend = RootInputBackend(factory)
        try {
            val result = backend.tap(1, 1)
            assertFalse(result.ok)
            assertEquals(0, result.exitCode)
            assertTrue(result.error.contains("Invalid arguments"))
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendKeyAndSwipeCommands() {
        val factory = FakeFactory(okHandler())
        val backend = RootInputBackend(factory)
        try {
            assertTrue(backend.swipe(1, 2, 3, 4, 250).ok)
            assertTrue(backend.longPress(5, 6, 800).ok)
            assertTrue(backend.key(3).ok)
            assertTrue(backend.key("KEYCODE_HOME", longPress = true).ok)
            val bodies = factory.processes.single().received.map { body(it) }
            assertTrue(bodies[0].contains("input swipe 1 2 3 4 250"))
            assertTrue(bodies[1].contains("input swipe 5 6 5 6 800"))
            assertTrue(bodies[2].contains("input keyevent 3"))
            assertTrue(bodies[3].contains("input keyevent --longpress KEYCODE_HOME"))
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendRestartsDeadProcessOnNextCommand() {
        val factory = FakeFactory(okHandler())
        val backend = RootInputBackend(factory)
        try {
            assertTrue(backend.tap(1, 1).ok)
            assertEquals(1, factory.processes.size)
            factory.processes[0].kill(143)

            val result = backend.tap(2, 2)
            assertTrue(result.ok)
            assertTrue(result.restarted)
            assertEquals(2, factory.processes.size)
            assertTrue(factory.processes[0].destroyed)
            assertTrue(backend.state() == RootInputBackend.State.READY)
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendRecoversAfterTimeoutByRestarting() {
        val hangFirst = AtomicBoolean(true)
        val factory = FakeFactory { process, script ->
            if (hangFirst.getAndSet(false)) {
                // Не отвечаем — имитируем зависший input.
            } else {
                process.respondToScript(script, "", 0)
            }
        }
        val backend = RootInputBackend(
            factory,
            RootInputBackend.Config(defaultTimeoutMs = 150, minTimeoutMs = 50, maxTimeoutMs = 5_000),
        )
        try {
            val timedOut = backend.tap(1, 1, timeoutMs = 120)
            assertFalse(timedOut.ok)
            assertTrue(timedOut.timedOut)
            assertTrue(timedOut.error.contains("timeout"))
            assertEquals(1, factory.processes.size)
            assertTrue(factory.processes[0].destroyed)
            assertEquals(RootInputBackend.State.STOPPED, backend.state())

            val recovered = backend.tap(2, 2, timeoutMs = 1_000)
            assertTrue(recovered.ok)
            assertTrue(recovered.restarted)
            assertEquals(2, factory.processes.size)
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendReportsShellExitBeforeMarkerAndRecovers() {
        val killFirst = AtomicBoolean(true)
        val factory = FakeFactory { process, script ->
            if (killFirst.getAndSet(false)) {
                process.kill(7)
            } else {
                process.respondToScript(script, "", 0)
            }
        }
        val backend = RootInputBackend(factory)
        try {
            val failed = backend.tap(1, 1, timeoutMs = 2_000)
            assertFalse(failed.ok)
            assertFalse(failed.timedOut)
            assertEquals(7, failed.exitCode)
            assertTrue(failed.error.contains("exited before completion"))
            assertEquals(RootInputBackend.State.STOPPED, backend.state())

            val recovered = backend.tap(2, 2)
            assertTrue(recovered.ok)
            assertTrue(recovered.restarted)
            assertEquals(2, factory.processes.size)
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendReportsMalformedMarkerAndRestarts() {
        val badFirst = AtomicBoolean(true)
        val factory = FakeFactory { process, script ->
            if (badFirst.getAndSet(false)) {
                val marker = extractMarker(script)!!
                process.sendRaw("\n" + marker + ":oops\n")
            } else {
                process.respondToScript(script, "", 0)
            }
        }
        val backend = RootInputBackend(factory)
        try {
            val failed = backend.tap(1, 1)
            assertFalse(failed.ok)
            assertTrue(failed.error.contains("malformed exit marker"))
            assertTrue(factory.processes[0].destroyed)

            val recovered = backend.tap(2, 2)
            assertTrue(recovered.ok)
            assertTrue(recovered.restarted)
            assertEquals(2, factory.processes.size)
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendReportsStartFailure() {
        val factory = RootInputProcessFactory { throw IOException("su not found") }
        val backend = RootInputBackend(factory)
        try {
            val result = backend.tap(1, 1)
            assertFalse(result.ok)
            assertTrue(result.error.contains("root shell start failed"))
            assertTrue(result.error.contains("su not found"))
            assertTrue(backend.lastError.contains("su not found"))
            assertFalse(backend.start())
        } finally {
            backend.close()
        }
    }

    @Test
    fun healthcheckVerifiesRootUid() {
        val uid = AtomicInteger(0)
        val factory = FakeFactory { process, script ->
            val out = if (body(script).contains("id -u")) "${uid.get()}\n" else ""
            process.respondToScript(script, out, 0)
        }
        val backend = RootInputBackend(factory)
        try {
            assertTrue(backend.healthcheck())
            assertTrue(body(factory.processes[0].received.single()).contains("id -u"))

            uid.set(2000)
            assertFalse(backend.healthcheck())
        } finally {
            backend.close()
        }
    }

    @Test
    fun backendSerializesConcurrentCommands() {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val factory = FakeFactory { process, script ->
            val now = active.incrementAndGet()
            while (true) {
                val prev = maxActive.get()
                if (now <= prev || maxActive.compareAndSet(prev, now)) break
            }
            try {
                Thread.sleep(60)
            } catch (_: InterruptedException) {
            }
            active.decrementAndGet()
            process.respondToScript(script, "", 0)
        }
        val backend = RootInputBackend(
            factory,
            RootInputBackend.Config(defaultTimeoutMs = 5_000, maxTimeoutMs = 5_000),
        )
        val pool = Executors.newFixedThreadPool(3)
        try {
            val start = CountDownLatch(1)
            val futures = (0 until 3).map { i ->
                pool.submit<RootInputBackend.Result> {
                    start.await()
                    backend.tap(10 + i, 20)
                }
            }
            start.countDown()
            val results = futures.map { it.get(10, TimeUnit.SECONDS) }
            assertTrue(results.all { it.ok })
            assertEquals(1, maxActive.get())
            assertEquals(1, factory.processes.size)
            assertEquals(3, factory.processes[0].received.size)
        } finally {
            pool.shutdownNow()
            backend.close()
        }
    }

    @Test
    fun backendRejectsCommandWhenQueueIsFull() {
        val firstReceived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val factory = FakeFactory { process, script ->
            firstReceived.countDown()
            release.await(3, TimeUnit.SECONDS)
            process.respondToScript(script, "", 0)
        }
        val backend = RootInputBackend(
            factory,
            RootInputBackend.Config(defaultTimeoutMs = 3_000, maxQueue = 1),
        )
        val pool = Executors.newSingleThreadExecutor()
        try {
            val first = pool.submit<RootInputBackend.Result> { backend.tap(1, 1) }
            assertTrue(firstReceived.await(3, TimeUnit.SECONDS))
            val second = backend.tap(2, 2)
            assertFalse(second.ok)
            assertTrue(second.error.contains("queue is full"))
            release.countDown()
            assertTrue(first.get(5, TimeUnit.SECONDS).ok)
            assertEquals(1, factory.processes.single().received.size)
        } finally {
            release.countDown()
            pool.shutdownNow()
            backend.close()
        }
    }

    @Test
    fun closeAndStartLifecycle() {
        val factory = FakeFactory(okHandler())
        val backend = RootInputBackend(factory)
        try {
            assertTrue(backend.tap(1, 2).ok)
            assertEquals(RootInputBackend.State.READY, backend.state())
            backend.close()
            assertEquals(RootInputBackend.State.STOPPED, backend.state())
            assertTrue(factory.processes[0].destroyed)

            val closedResult = backend.tap(3, 4)
            assertFalse(closedResult.ok)
            assertTrue(closedResult.error.contains("closed"))

            assertTrue(backend.restart() || backend.start())
            val reopened = backend.tap(5, 6)
            assertTrue(reopened.ok)
            assertEquals(2, factory.processes.size)
        } finally {
            backend.close()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun protocolRejectsMarkerWithColon() {
        RootInputProtocol.buildScriptLine(listOf("input tap 1 2"), "bad:marker")
    }

    @Test(expected = IllegalArgumentException::class)
    fun protocolRejectsMarkerWithQuote() {
        RootInputProtocol.buildScriptLine(listOf("input tap 1 2"), "bad'marker")
    }
}
