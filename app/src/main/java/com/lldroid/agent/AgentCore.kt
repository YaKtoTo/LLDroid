package com.lldroid.agent

import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Агент в стиле OpenCode: модель ведёт, инструменты исполняют.
 *
 * Цикл: system + история сообщений → ответ модели (thinking + вызов ОДНОГО
 * инструмента) → исполнение → результат и свежий снимок экрана обратно
 * модели → повтор. Цикл заканчивается только ответом done + проверкой
 * (verify) по свежему экрану. Никаких жёстких планов и шагов снаружи.
 */
object AgentCore {
    data class ChatTurn(val role: String, val text: String)

    sealed interface AgentEvent {
        data class Thinking(val text: String) : AgentEvent
        data class ToolCall(val title: String, val detail: String, val ok: Boolean) : AgentEvent
        data class Note(val text: String) : AgentEvent
        data class Reply(val text: String) : AgentEvent
        data object Verifying : AgentEvent
    }

    private fun systemPrompt(): String {
        val language = AppText.responseLanguage()
        return """
You are LLDroid, an agent controlling an Android phone. The user's interface language is $language; reply and write the final summary in $language.

You have these tools — reply with ONE tool call per message:
- tap {"x":int,"y":int} — tap at screen coordinates
- swipe {"x1":int,"y1":int,"x2":int,"y2":int} — swipe gesture
- input_text {"text":str} — type into the focused field (tap the field first)
- press_key {"key":"HOME"|"BACK"} — system button
- press_recents {} — open recent apps
- launch_app {"package":str} — the ONLY way to open apps. NEVER use shell with am start/monkey/input — the app has no shell/INJECT_EVENTS rights, it always fails.
- wait {"ms":int} — pause
- shell {"cmd":str} — /bin/sh -c, cwd is the app files dir, timeout 15s (exit 124), stdout+stderr (stderr is never hidden). Non-interactive: no su/sudo/mount/reboot, no writing outside cwd except reading /sdcard (EACCES there means missing permission — reply, don't retry). `logcat` auto-escalates via root/Shizuku when enabled in Settings; without them it shows only this app's logs. Useful diagnostic commands that work: dumpsys, pm, getprop, ls/cat on /sdcard.
- screenshot {"path":str?} — save a pixel-perfect PNG of the current screen, returns the saved path. Always available. Remember this ability — use it to preserve error dialogs, images or anything OCR might miss, BEFORE it disappears. Default path goes to Download (or app files).
- ocr {} — run on-device OCR on a fresh screenshot and return text fragments with coordinates. Use it when the accessibility tree lacks text or labels.
- ui_tree {} — return the full accessibility tree XML. Use it when the compact tree is not detailed enough.
- see {"question":str?} — ask the selected multimodal LLM to look at a fresh screenshot and answer a question about the visual layout, icons or images. Works only with image-capable providers; otherwise use ocr/ui_tree.
- done {"summary":str} — the goal is achieved. Use ONLY when the current screen proves it.
- reply {"text":str} — answer the user in chat. Use when the goal is a question or conversation and no device action is needed. Ends the run immediately.

By default every step includes a compact accessibility tree. Use the extra observation tools (ocr, ui_tree, see) only when that tree is not enough.

Rules:
- If the goal is a question, explanation or chit-chat, use reply (in $language). NEVER operate the phone for conversation.
- Observation tool results (ocr, ui_tree, see) are delivered to you, not posted as chat messages. Do not try to make them visible in your own UI; answer the user with reply/done and include the relevant text.
- You live inside the LLDroid app (package com.lldroid.agent). NEVER tap or type into your own window (no tap/input_text on com.lldroid.agent) — your answers reach the user ONLY through reply/done, never through input_text.
- Ignore your own status bubble: a small LLDroid indicator may float in a screen corner (package com.lldroid.agent). It is YOURS — never tap it, never mention it. It does not block touches outside its tiny area.
- You execute tasks on the device. Do NOT diagnose, debug or "repair" the LLDroid app itself, its permissions, vision or settings — that is the developer's job. If something in the app looks broken, just tell the user via reply.
- Files: your own app directory is always writable. User files under /sdcard need the «All files» permission — if you get EACCES/Permission denied there, tell the user (in $language, via reply) to grant it instead of retrying blindly. NEVER run destructive commands (rm -rf outside your dir, mkfs, dd, reboot); list/read before writing.

After each tool you get its result plus a fresh UI snapshot. Elements look like: [i] TYPE "label" @ (x,y). Use exact coordinates from the snapshot. If the snapshot is degraded, reason about what changed and vary your approach (scroll, BACK, HOME, search) instead of repeating the same call.

In OCR mode elements are text fragments (TYPE is always TXT, nothing is marked clickable): tap by coordinates, WxH after @ is the fragment size. Prefer tapping the center of the matching fragment.

Reply ONLY with JSON: {"thinking":"...","action":"tap|swipe|input_text|press_key|launch_app|press_recents|wait|shell|screenshot|ocr|ui_tree|see|done|reply","params":{...}}
""".trimIndent()
    }

    suspend fun execute(
        task: String, history: List<ChatTurn> = emptyList(), onEvent: (AgentEvent) -> Unit,
    ): String {
        Log.d("LLDroid", "TASK: $task")
        return withContext(Dispatchers.IO) {
            lastTreeHash = null
            lastTreePkg = null
            val messages = JSONArray()
            messages.put(msg("system", systemPrompt()))
            for (turn in history.takeLast(10)) {
                val role = if (turn.role == "user") "user" else "assistant"
                messages.put(msg(role, turn.text.take(600)))
            }
            messages.put(msg("user", "Goal: $task"))

            var lastAction = ""
            var lastParams = ""
            var repeatCount = 0
            var actionsDone = 0
            val maxIters = SettingsManager.actionLimit

            for (iter in 1..maxIters) {
                val uiSummary = LldroidAccessibilityService.getUiSummary().take(2500)
                val currentApp = extractPackage(LldroidAccessibilityService.getUiTree())
                messages.put(msg("user", "Current app: ${currentApp.ifBlank { "unknown" }}\nUI:\n$uiSummary"))

                val raw = callLLM(messages, 2048)
                Log.d("LLDroid", "LLM: ${raw.take(200)}")
                val action = parseAction(raw)
                if (action == null) {
                    Log.d("LLDroid", "ERROR: model reply is not valid JSON")
                    messages.put(msg("user", "Your reply was not valid JSON. Reply ONLY with {\"thinking\",\"action\",\"params\"}."))
                    continue
                }
                messages.put(msg("assistant", raw))

                val actionName = action.optString("action")
                if (actionName.isBlank()) {
                    Log.d("LLDroid", "ERROR: empty action name in model reply")
                    messages.put(msg("user", "Your JSON had no action name. Reply with one of the listed tools only."))
                    continue
                }
                val params = action.optJSONObject("params") ?: JSONObject()
                val thinking = action.optString("thinking", "")
                if (thinking.isNotEmpty()) {
                    Log.d("LLDroid", "THINK: $thinking")
                    onEvent(AgentEvent.Thinking(thinking))
                }

                if (actionName == "reply") {
                    val text = params.optString("text", "").ifBlank { "…" }
                    Log.d("LLDroid", "REPLY: ${text.take(200)}")
                    onEvent(AgentEvent.Reply(text))
                    return@withContext text
                }

                if (actionName == "done") {
                    val summary = params.optString("summary", "").ifBlank { "OK" }
                    onEvent(AgentEvent.Verifying)
                    TesseractVisionProvider.invalidateCache()
                    val verdict = verify(task, LldroidAccessibilityService.getUiSummary().take(2500))
                    if (verdict == null) {
                        messages.put(msg("user", "Verification was inconclusive. Look at the fresh screen and continue, or call done again with evidence."))
                        continue
                    }
                    if (verdict.first) {
                        return@withContext AppText.f(
                            "Готово: {0}\n{1}\nДействий выполнено: {2}",
                            task,
                            summary,
                            actionsDone,
                        )
                    }
                    Log.d("LLDroid", "VERIFY: failed — ${verdict.second}")
                    onEvent(
                        AgentEvent.Note(
                            AppText.f("Проверка не прошла: {0} — продолжаю…", verdict.second),
                        ),
                    )
                    messages.put(msg("user", "Verification FAILED: ${verdict.second}. The goal is not achieved yet. Continue working."))
                    continue
                }

                val paramsStr = params.toString()
                if (actionName == lastAction && paramsStr == lastParams) {
                    repeatCount++
                } else {
                    repeatCount = 0
                }
                lastAction = actionName
                lastParams = paramsStr

                if (actionName == "wait") {
                    val ms = params.optLong("ms", 1000)
                    onEvent(AgentEvent.ToolCall("wait", AppText.f("{0} мс", ms), true))
                    delay(ms)
                    messages.put(msg("user", "Waited $ms ms."))
                    continue
                }

                if (actionName == "screenshot") {
                    val path = params.optString("path")
                    val saved = ActionExecutor.saveScreenshot(path)
                    val ok = saved.isNotBlank()
                    val noteUi = if (ok) {
                        AppText.f("сохранён: {0}", saved)
                    } else {
                        AppText.t("не удалось сохранить")
                    }
                    val noteModel = if (ok) "saved: $saved" else "failed to save"
                    Log.d("LLDroid", "SCREENSHOT: $noteUi")
                    onEvent(AgentEvent.ToolCall("screenshot", noteUi.take(200), ok))
                    messages.put(msg("user", "Tool screenshot: $noteModel"))
                    continue
                }

                if (actionName == "ocr") {
                    val (ok, text) = runOcr()
                    onEvent(AgentEvent.ToolCall("ocr", text.take(120), ok))
                    messages.put(msg("user", "OCR result:\n${text.take(6000)}"))
                    actionsDone++
                    continue
                }

                if (actionName == "ui_tree") {
                    val xml = fullUiTree()
                    val ok = xml.isNotBlank() &&
                        xml != AppText.t("Дерево UI недоступно")
                    onEvent(AgentEvent.ToolCall("ui_tree", "${xml.length} chars", ok))
                    messages.put(msg("user", "Full UI tree XML:\n${xml.take(8000)}"))
                    actionsDone++
                    continue
                }

                if (actionName == "see") {
                    val question = params.optString(
                        "question",
                        "Describe the current Android screen: visible text, important " +
                            "controls, icons and their approximate positions.",
                    )
                    val (ok, text) = runVision(question)
                    onEvent(
                        AgentEvent.ToolCall("see(\"${short(question)}\")", text.take(120), ok),
                    )
                    messages.put(msg("user", "Vision result:\n$text"))
                    actionsDone++
                    continue
                }

                if (actionName == "shell") {
                    val cmd = params.optString("cmd")
                    val cwd = try {
                        LldroidAccessibilityService.instance?.filesDir?.absolutePath
                    } catch (_: Exception) {
                        null
                    } ?: "?"
                    val res = ActionExecutor.shell(cmd)
                    val ok = res.exitCode == 0
                    fun cap(s: String, n: Int): String =
                        if (s.length <= n) s else s.take(n) + "\n...[truncated ${s.length - n} chars]"
                    val warnLine = if (cmd.trimStart().startsWith("logcat") && res.backend == "plain") {
                        "\nWARNING: no privilege escalation (Shizuku/root disabled) — this log shows ONLY processes running under LLDroid's own UID. Other apps' logs are NOT visible."
                    } else ""
                    val body = "shell cmd: $cmd\nbackend: ${res.backend}\ncwd: $cwd\nexit: ${res.exitCode}\n" +
                            "stdout:\n${cap(res.stdout, 800).ifBlank { "(empty)" }}\n" +
                            "stderr:\n${cap(res.stderr, 800).ifBlank { "(empty)" }}" + warnLine
                    Log.d("LLDroid", "SHELL: $cmd -> ${res.exitCode}")
                    onEvent(AgentEvent.ToolCall("shell(\"${short(cmd)}\")", body.take(500), ok))
                    messages.put(msg("user", "Tool result shell:\n$body"))
                    continue
                }

                val ok = try {
                    executeAction(actionName, params)
                } catch (e: Exception) {
                    Log.w("LLDroid", "action $actionName threw: ${e.message}")
                    false
                }
                delay(when (actionName) {
                    "launch_app" -> 2500L
                    "press_key" -> 800L
                    "tap" -> 500L
                    else -> 300L
                })
                val changed = screenChanged()
                val label = formatAction(actionName, params)
                val noteUi = when {
                    ok && changed -> AppText.t("сработало, экран изменился")
                    ok && !changed -> AppText.t("отправлено, но экран не изменился")
                    else -> AppText.t("НЕ сработало")
                }
                val noteModel = when {
                    ok && changed -> "worked, screen changed"
                    ok && !changed -> "sent, but the screen did not change"
                    else -> "did not work"
                }
                actionsDone++
                Log.d("LLDroid", "ACTION: $label -> $ok changed=$changed")
                onEvent(AgentEvent.ToolCall(label, noteUi, ok))

                val repeatHint = if (repeatCount >= 2) {
                    " Hint: you already tried this $repeatCount times with no progress — try a DIFFERENT approach (BACK, HOME, scroll, search)."
                } else ""
                messages.put(msg("user", "Tool $label: ${if (ok) "OK" else "FAIL"} ($noteModel).$repeatHint"))
            }
            return@withContext AppText.f(
                "Не удалось подтвердить результат за {0} шагов. Проверьте экран вручную.",
                maxIters,
            )
        }
    }

    private var lastTreeHash: Int? = null
    private var lastTreePkg: String? = null

    private suspend fun runOcr(): Pair<Boolean, String> {
        val srv = LldroidAccessibilityService.instance
            ?: return false to AppText.t("Служба доступности недоступна")
        val ready = TesseractVisionProvider.awaitReady(srv.applicationContext)
        if (!ready) {
            return false to AppText.f(
                "OCR не готов: {0}",
                TesseractVisionProvider.statusText(),
            )
        }
        TesseractVisionProvider.invalidateCache()
        val bitmap = ActionExecutor.captureScreenshotBitmap()
            ?: return false to AppText.t("Не удалось получить скриншот")
        return try {
            true to TesseractVisionProvider.getUiSummary(bitmap, srv.cacheDir)
        } finally {
            bitmap.recycle()
        }
    }

    private fun fullUiTree(): String {
        val xml = LldroidAccessibilityService.getUiTree()
        return if (xml.isBlank()) AppText.t("Дерево UI недоступно") else xml.take(8000)
    }

    private suspend fun runVision(question: String): Pair<Boolean, String> {
        val srv = LldroidAccessibilityService.instance
            ?: return false to AppText.t("Служба доступности недоступна")
        val bitmap = ActionExecutor.captureScreenshotBitmap()
            ?: return false to AppText.t("Не удалось получить скриншот")
        val png = try {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) {
                return false to AppText.t("Не удалось закодировать скриншот")
            }
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
        val provider = SettingsManager.llmProvider
        val apiKey = SettingsManager.apiKey(provider)
        if (apiKey.isBlank()) {
            return false to AppText.f(
                "API-ключ {0} не задан. Откройте Настройки → API, выберите провайдера и " +
                    "сохраните ключ.",
                provider.label,
            )
        }
        val model = SettingsManager.model(provider)
        return try {
            true to LlmApi.describeImage(provider, apiKey, model, question, png, 512)
        } catch (e: Exception) {
            false to AppText.f(
                "Зрение недоступно: {0}. Используйте OCR или дерево UI.",
                e.message ?: "",
            )
        }
    }

    private fun screenChanged(): Boolean {
        val cur = LldroidAccessibilityService.getUiTree()
        val hash = cur.hashCode()
        val pkg = extractPackage(cur)
        val changed = lastTreeHash == null || hash != lastTreeHash || pkg != lastTreePkg
        lastTreeHash = hash
        lastTreePkg = pkg
        return changed
    }

    /** Проверка заявления done по свежему экрану. true/false + причина, null — непонятно. */
    private suspend fun verify(task: String, uiSummary: String): Pair<Boolean, String>? {
        val prompt = """
Goal: $task
Current screen:
$uiSummary

Is the goal fully achieved on this screen? Reply ONLY: {"verdict":"yes"|"no","reason":"..."}
""".trimIndent()
        Log.d("LLDroid", "VERIFY: asking model")
        val raw = try {
            callLLM(JSONArray().put(msg("user", prompt)), 256)
        } catch (e: Exception) {
            Log.d("LLDroid", "VERIFY: error ${e.message}")
            return null
        }
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start !in 0 until end) return null
            val json = JSONObject(raw.substring(start, end + 1))
            val verdict = json.optString("verdict", "").lowercase()
            val reason = json.optString("reason", "").ifBlank { AppText.t("без пояснения") }
            Log.d("LLDroid", "VERIFY: $verdict — $reason")
            when (verdict) {
                "yes" -> true to reason
                "no" -> false to reason
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun msg(role: String, content: String): JSONObject =
        JSONObject().apply { put("role", role); put("content", content) }

    private fun extractPackage(xml: String): String {
        return (Regex("""package="([^"]*)"""").find(xml)?.groupValues?.get(1)
            ?: Regex("""package='([^']*)'""").find(xml)?.groupValues?.get(1) ?: "")
    }

    private fun parseAction(jsonText: String): JSONObject? {
        val text = jsonText.trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start !in 0 until end) return null
        return try { JSONObject(text.substring(start, end + 1)) } catch (_: Exception) { null }
    }

    private fun short(s: String, n: Int = 60): String =
        if (s.length <= n) s else s.take(n - 1) + "…"

    private fun formatAction(name: String, params: JSONObject): String = when (name) {
        "launch_app" -> "launch_app(${params.optString("package")})"
        "input_text" -> "input_text(\"${short(params.optString("text"))}\")"
        "press_key" -> "press_key(${params.optString("key")})"
        "tap" -> "tap(${params.optInt("x")}, ${params.optInt("y")})"
        "swipe" -> "swipe(${params.optInt("x1")},${params.optInt("y1")}->" +
                "${params.optInt("x2")},${params.optInt("y2")})"
        "wait" -> "wait(${params.optLong("ms")}ms)"
        "shell" -> "shell(\"${short(params.optString("cmd"))}\")"
        "screenshot" -> "screenshot"
        "ocr" -> "ocr"
        "ui_tree" -> "ui_tree"
        "see" -> "see(\"${short(params.optString("question"))}\")"
        "press_recents" -> "press_recents"
        "done" -> "done"
        else -> "$name()"
    }

    private fun executeAction(name: String, params: JSONObject): Boolean {
        return when (name) {
            "tap" -> exec { ActionExecutor.tap(params.optInt("x"), params.optInt("y"), it) }
            "swipe" -> exec {
                ActionExecutor.swipe(
                    params.optInt("x1"), params.optInt("y1"),
                    params.optInt("x2"), params.optInt("y2"),
                    params.optLong("duration_ms", 300), it,
                )
            }
            "input_text" -> exec { ActionExecutor.inputText(params.optString("text"), it) }
            "press_key" -> exec {
                when (params.optString("key").uppercase()) {
                    "HOME" -> ActionExecutor.pressHome(it)
                    "BACK" -> ActionExecutor.pressBack(it)
                    "RECENTS" -> ActionExecutor.pressRecents(it)
                    else -> it(false)
                }
            }
            "press_recents" -> exec { ActionExecutor.pressRecents(it) }
            "launch_app" -> {
                val pkg = params.optString("package")
                if (pkg.isEmpty()) return false
                val srv = LldroidAccessibilityService.instance ?: return false
                exec { ActionExecutor.launchApp(srv, pkg, it) }
            }
            else -> false
        }
    }

    private fun exec(block: ((Boolean) -> Unit) -> Unit): Boolean {
        var result = false
        val latch = CountDownLatch(1)
        block { r -> result = r; latch.countDown() }
        latch.await(3, TimeUnit.SECONDS)
        return result
    }

    private suspend fun callLLM(messages: JSONArray, maxTokens: Int): String {
        val provider = SettingsManager.llmProvider
        val apiKey = SettingsManager.apiKey(provider)
        if (apiKey.isBlank()) {
            throw IllegalStateException(
                AppText.f(
                    "API-ключ {0} не задан. Откройте Настройки → API, выберите провайдера и " +
                        "сохраните ключ.",
                    provider.label,
                ),
            )
        }
        val model = SettingsManager.model(provider)
        return LlmApi.complete(provider, apiKey, model, messages, maxTokens)
    }
}
