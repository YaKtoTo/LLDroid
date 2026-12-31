package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Структурированные ошибки инструментов и dry-run для действий агента.
 *
 * Ошибка всегда возвращается модели как JSON:
 * {"ok":false,"error":{"code":"INVALID_PARAMS","reason":"...","hint":"...","retryable":false}}
 *
 * Dry-run (`"dry_run":true` на верхнем уровне или в params) проверяет параметры
 * и возвращает предпросмотр действия/батча с предупреждениями об опасных шагах,
 * не выполняя их.
 */
internal object ToolProtocol {
    data class Failure(
        val code: String,
        val reason: String,
        val hint: String,
        val retryable: Boolean = false,
    )

    val ACTIONS: Set<String> = setOf(
        "tap", "swipe", "drag", "long_press", "input_text", "paste_text", "scroll",
        "scroll_to", "clipboard_get", "clipboard_set", "request_permission",
        "check_permission", "ui_dump", "press_key", "bubble", "press_recents",
        "launch_app", "wait", "wait_for", "wait_gone", "wait_stable",
        "wait_for_change", "wait_event", "events_recent", "ui_diff", "screen_diff",
        "system", "memory_save", "memory_search", "memory_list", "memory_delete",
        "ask_user", "shell", "shell_logs", "shell_kill", "shell_jobs", "shell_parallel",
        "shell_session_open", "shell_session_send", "shell_session_close", "file_list",
        "file_read", "file_grep", "file_tail", "file_write", "file_move", "file_copy",
        "file_mkdir", "web_search", "webfetch", "screenshot", "ocr", "ocr_region",
        "ui_tree", "see", "see_file", "see_region", "see_grid", "done", "reply",
        "annotate", "todo_write", "doctor", "skill", "skill_file", "mcp_call",
        "mcp_install", "mcp_remove", "skill_install", "skill_remove",
    )

    private val DANGEROUS_SHELL: List<Pair<Regex, String>> = listOf(
        Regex(
            """\brm\s+[^;&|]*(-[a-zA-Z]*r[a-zA-Z]*f|-[a-zA-Z]*f[a-zA-Z]*r|--recursive)""",
            RegexOption.IGNORE_CASE,
        ) to "recursive delete (rm -rf)",
        Regex(
            """\brm\s+[^;&|]*-[a-zA-Z]*r[a-zA-Z]*\s+[^;&|]*-[a-zA-Z]*f""",
            RegexOption.IGNORE_CASE,
        ) to "recursive delete (rm -rf)",
        Regex("""\b(mkfs(\.[a-z0-9]+)?|wipefs|fdisk|parted)\b""") to "filesystem/partition modification",
        Regex("""\bdd\s+if=""") to "raw disk write (dd)",
        Regex("""\b(reboot|shutdown|poweroff|fastboot)\b""") to "device reboot/flash command",
        Regex("""\b(pm\s+(uninstall|clear)|settings\s+(put|delete)|content\s+delete)\b""") to
            "Android state modification",
        Regex("""\b(magisk|su\s+-c|sudo\s+)\b""") to "privilege/root command",
        Regex("""\bchmod\s+-R\s+777\b""") to "recursive world-writable permissions",
        Regex("""\b(curl|wget)\b[^\n]*\|\s*(ba)?sh\b""") to "piping downloaded script to shell",
    )

    fun isDryRun(action: JSONObject, params: JSONObject): Boolean =
        action.optBoolean("dry_run", false) || params.optBoolean("dry_run", false)

    fun errorJson(failure: Failure): JSONObject = JSONObject()
        .put("ok", false)
        .put(
            "error",
            JSONObject()
                .put("code", failure.code)
                .put("reason", failure.reason)
                .put("hint", failure.hint)
                .put("retryable", failure.retryable),
        )

    fun errorJson(code: String, reason: String, hint: String, retryable: Boolean = false): JSONObject =
        errorJson(Failure(code, reason, hint, retryable))

    fun errorMessage(failure: Failure): String = errorJson(failure).toString()

    fun errorMessage(
        code: String,
        reason: String,
        hint: String,
        retryable: Boolean = false,
    ): String = errorMessage(Failure(code, reason, hint, retryable))

    /** commands может прийти как JSONArray или строкой с JSON-массивом. */
    internal fun commandsArray(params: JSONObject): JSONArray? {
        params.optJSONArray("commands")?.let { return it }
        val raw = params.opt("commands") as? String ?: return null
        return try {
            JSONArray(raw.trim())
        } catch (_: Exception) {
            null
        }
    }

    private val BATCH_ACTIONS = setOf(
        "tap", "swipe", "drag", "long_press", "input_text",
        "paste_text", "scroll", "press_key", "launch_app", "press_recents", "wait",
    )

    fun validateBatchStep(name: String, params: JSONObject): Failure? {
        if (name == "done" || name == "reply") {
            return Failure(
                "TERMINAL_IN_BATCH",
                "$name is not allowed inside a batch.",
                "Execute the batch, read its result, then call $name as a separate next message.",
            )
        }
        if (name in ACTIONS && name !in BATCH_ACTIONS) {
            return Failure(
                "UNSUPPORTED_IN_BATCH",
                "$name is not allowed inside a batch.",
                "Batch supports only UI steps (tap/swipe/drag/long_press/input_text/paste_text/" +
                    "scroll/press_key/launch_app/press_recents/wait); call other tools separately.",
            )
        }
        return validate(name, params)
    }

    fun validate(name: String, params: JSONObject): Failure? {
        if (name !in ACTIONS) {
            return Failure(
                "UNKNOWN_ACTION",
                "Unknown action '$name'.",
                "Use one of the listed action names; for several steps use {\"actions\":[...]}.",
            )
        }
        fun str(key: String): String = if (params.isNull(key)) "" else params.optString(key, "").trim()
        fun has(key: String): Boolean = params.has(key) && !params.isNull(key)
        fun number(key: String): Boolean = when (val value = params.opt(key)) {
            is Number -> value.toDouble().isFinite()
            is String -> value.trim().toDoubleOrNull()?.isFinite() == true
            else -> false
        }
        fun positive(key: String): Boolean = number(key) && params.optDouble(key, 0.0) > 0.0
        fun invalid(reason: String, hint: String): Failure =
            Failure("INVALID_PARAMS", "$name: $reason", hint)

        return when (name) {
            "tap" -> {
                val locator = str("text").isNotBlank() || str("rid").isNotBlank() || has("node")
                val coords = has("x") && has("y")
                when {
                    has("node") && !number("node") ->
                        invalid("node must be a number", "Pass node as an integer index from the UI tree.")
                    !locator && !coords ->
                        invalid("missing target", "Pass node, text, rid, or both x and y.")
                    coords && (!number("x") || !number("y")) ->
                        invalid("x and y must be numbers", "Pass screen coordinates as integers.")
                    else -> null
                }
            }
            "swipe", "drag" -> {
                if (!has("x1") || !has("y1") || !has("x2") || !has("y2")) {
                    invalid("missing coordinates", "Pass x1, y1, x2, y2 (screen pixels).")
                } else if (!number("x1") || !number("y1") || !number("x2") || !number("y2")) {
                    invalid("coordinates must be numbers", "Pass x1, y1, x2, y2 as screen pixels.")
                } else null
            }
            "long_press" -> {
                if (!has("x") || !has("y")) {
                    invalid("missing coordinates", "Pass x and y (screen pixels).")
                } else if (!number("x") || !number("y")) {
                    invalid("coordinates must be numbers", "Pass x and y as screen pixels.")
                } else null
            }
            "input_text", "paste_text", "clipboard_set" -> {
                if (!has("text")) {
                    invalid("missing text", "Pass params.text (an empty string is allowed for input_text with clear=true).")
                } else null
            }
            "scroll_to", "wait_for", "wait_gone" -> {
                if (str("text").isBlank() && str("rid").isBlank()) {
                    invalid("missing text or rid", "Pass text or rid of the element to find.")
                } else null
            }
            "press_key" -> {
                val key = str("key").uppercase()
                if (key !in setOf("HOME", "BACK", "RECENTS", "ENTER", "RETURN")) {
                    invalid("unsupported key '${str("key")}'", "Use HOME, BACK, RECENTS or ENTER.")
                } else null
            }
            "bubble" -> {
                if (str("corner").isBlank() && !(has("x") && has("y"))) {
                    invalid("missing corner or x/y", "Pass corner (top_left|top_right|bottom_left|bottom_right) or x and y.")
                } else null
            }
            "launch_app" -> {
                if (str("package").isBlank()) {
                    invalid("missing package", "Pass the Android package name, e.g. com.android.settings.")
                } else null
            }
            "shell" -> {
                if (str("cmd").isBlank()) {
                    invalid("missing cmd", "Pass the shell command string in params.cmd.")
                } else null
            }
            "shell_logs", "shell_kill" -> {
                if (str("id").isBlank()) {
                    invalid("missing job id", "Pass id returned by shell with background=true.")
                } else null
            }
            "shell_parallel" -> {
                val commands = commandsArray(params)
                if (commands == null || commands.length() == 0) {
                    invalid("missing commands", "Pass commands: an array of 1-5 command strings or {cmd:...} objects.")
                } else if (commands.length() > 5) {
                    invalid("too many commands (${commands.length()})", "Pass 1-5 independent commands per shell_parallel call.")
                } else {
                    var bad = false
                    for (i in 0 until commands.length()) {
                        when (val item = commands.opt(i)) {
                            is String -> if (item.isBlank()) bad = true
                            is JSONObject -> if (item.isNull("cmd") || item.optString("cmd", "").isBlank()) bad = true
                            else -> bad = true
                        }
                    }
                    if (bad) {
                        invalid("empty or invalid command", "Each command must be a non-empty string or {cmd:...} object.")
                    } else null
                }
            }
            "shell_session_send" -> {
                if (str("id").isBlank() || str("cmd").isBlank()) {
                    invalid("missing id or cmd", "Pass the session id and the command string.")
                } else null
            }
            "shell_session_close" -> {
                if (str("id").isBlank()) {
                    invalid("missing session id", "Pass id returned by shell_session_open.")
                } else null
            }
            "file_write" -> {
                if (str("path").isBlank()) {
                    invalid("missing path", "Pass params.path.")
                } else if (!has("content")) {
                    invalid("missing content", "Pass content (use \"\" to truncate explicitly).")
                } else null
            }
            "file_list", "file_read", "file_tail", "file_mkdir" -> {
                if (str("path").isBlank()) {
                    invalid("missing path", "Pass params.path.")
                } else null
            }
            "file_grep" -> {
                if (str("path").isBlank() || !has("pattern")) {
                    invalid("missing path or pattern", "Pass path and pattern (regex).")
                } else null
            }
            "file_move", "file_copy" -> {
                if (str("from").isBlank() || str("to").isBlank()) {
                    invalid("missing from/to", "Pass params.from and params.to.")
                } else null
            }
            "web_search" -> {
                if (str("query").isBlank()) {
                    invalid("missing query", "Pass params.query.")
                } else null
            }
            "webfetch" -> {
                val url = str("url")
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    invalid("invalid url", "Pass an http:// or https:// URL.")
                } else null
            }
            "memory_save" -> {
                if (str("text").isBlank()) {
                    invalid("empty fact", "Pass text (never passwords/tokens/card data).")
                } else null
            }
            "memory_delete" -> {
                if (!number("id")) {
                    invalid("missing id", "Pass numeric id from memory_list.")
                } else null
            }
            "ask_user" -> {
                if (str("question").isBlank()) {
                    invalid("empty question", "Pass a non-empty question string.")
                } else null
            }
            "see_file" -> {
                if (str("path").isBlank()) {
                    invalid("missing path", "Pass the file path to look at.")
                } else null
            }
            "see_region", "ocr_region" -> {
                if (!number("x") || !number("y") || !positive("w") || !positive("h")) {
                    invalid("invalid region", "Pass numeric x, y and positive w/h in screen pixels.")
                } else null
            }
            "request_permission" -> {
                if (str("kind") !in setOf(
                        "files",
                        "accessibility",
                        "overlay",
                        "notifications",
                        "write_settings",
                    )
                ) {
                    invalid(
                        "unsupported kind '${str("kind")}'",
                        "Use kind: files, accessibility, overlay, notifications or write_settings.",
                    )
                } else null
            }
            "system" -> {
                if (str("kind").isBlank()) {
                    invalid("missing kind", "Pass system kind, e.g. quick_settings, notifications, lock_screen.")
                } else null
            }
            "annotate" -> {
                if (str("action").isBlank() && !has("items") && !has("annotations")) {
                    invalid("missing action", "Pass action: circle|highlight|text|clear (or items array).")
                } else null
            }
            "todo_write" -> {
                if (params.optJSONArray("todos") == null && params.optJSONArray("steps") == null) {
                    invalid("missing todos", "Pass todos: [{id,title,status}] (1-20 steps).")
                } else null
            }
            "skill_file" -> {
                if (str("name").isBlank() || str("file").isBlank()) {
                    invalid("missing name or file", "Pass skill name and relative file path.")
                } else null
            }
            "mcp_call" -> {
                if (str("server").isBlank() || str("tool").isBlank()) {
                    invalid("missing server or tool", "Pass server, tool and arguments (JSON object).")
                } else null
            }
            "mcp_install" -> {
                val name = str("name")
                val url = str("url")
                val urlOk = url.isNotBlank() && okhttp3.HttpUrl.Companion.run {
                    url.toHttpUrlOrNull()?.let { parsed ->
                        parsed.scheme in setOf("http", "https") &&
                            (parsed.scheme != "http" || parsed.host in setOf("localhost", "127.0.0.1", "10.0.2.2", "::1", "[::1]"))
                    } ?: false
                }
                when {
                    name.isBlank() || url.isBlank() ->
                        invalid("missing name or url", "Pass name and url (optional auth_token/display_name).")
                    !Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$").matches(name) ->
                        invalid("invalid name", "Use letters/digits/._- (up to 64 chars).")
                    !urlOk ->
                        invalid("invalid url", "Use an http(s) URL; cleartext HTTP only for localhost/127.0.0.1.")
                    else -> null
                }
            }
            "mcp_remove", "skill_remove" -> {
                if (str("name").isBlank()) {
                    invalid("missing name", "Pass name of the MCP server or skill.")
                } else null
            }
            "skill_install" -> {
                val url = str("url")
                val path = str("path")
                val text = str("text")
                when {
                    url.isBlank() && path.isBlank() && text.isBlank() ->
                        invalid("missing source", "Pass url, path (absolute) or text (SKILL.md/JSON).")
                    url.isNotBlank() -> {
                        val err = SkillUrlPolicy.validate(url)
                        if (err != null) invalid(err.reason, err.hint) else null
                    }
                    path.isNotBlank() && !path.startsWith("/") ->
                        invalid("path must be absolute", "Use /sdcard/Download/skill.zip or pass inline text.")
                    else -> null
                }
            }
            else -> null
        }
    }

    fun dryRunPreview(name: String, params: JSONObject): JSONObject {
        val warnings = warningsFor(name, params)
        return JSONObject()
            .put("ok", true)
            .put("dry_run", true)
            .put("action", name)
            .put("preview", previewFor(name, params))
            .put("warnings", JSONArray(warnings))
    }

    fun dryRunBatch(actions: JSONArray): JSONObject {
        val steps = JSONArray()
        val warnings = linkedSetOf<String>()
        var ok = true
        val limit = minOf(actions.length(), 10)
        for (i in 0 until limit) {
            val step = actions.optJSONObject(i)
            if (step == null) {
                ok = false
                steps.put(
                    i,
                    JSONObject().put("step", i + 1).put("ok", false).put(
                        "error",
                        errorJson(
                            "INVALID_PARAMS",
                            "Batch step is not a JSON object.",
                            "Each step must be {action, params}.",
                        ).getJSONObject("error"),
                    ),
                )
                ok = false
                break
            }
            val action = step.optString("action").trim()
            val params = step.optJSONObject("params") ?: JSONObject()
            val failure = validateBatchStep(action, params)
            if (failure != null) {
                ok = false
                steps.put(
                    i,
                    JSONObject().put("step", i + 1).put("action", action).put("ok", false)
                        .put("error", errorJson(failure).getJSONObject("error")),
                )
                break
            } else {
                warnings += warningsFor(action, params)
                val preview = JSONObject()
                    .put("step", i + 1)
                    .put("action", action)
                    .put("ok", true)
                    .put("preview", previewFor(action, params))
                if (step.has("if_exists")) preview.put("if_exists", step.opt("if_exists"))
                steps.put(i, preview)
            }
        }
        if (actions.length() > limit) {
            ok = false
            warnings += "batch truncated to $limit steps (more than 10 provided)"
        }
        return JSONObject()
            .put("ok", ok)
            .put("dry_run", true)
            .put("action", "batch")
            .put("steps", steps)
            .put("warnings", JSONArray(warnings.toList()))
    }

    fun warningsFor(name: String, params: JSONObject): List<String> {
        val out = ArrayList<String>()
        val cmds = when (name) {
            "shell" -> listOf(params.optString("cmd"))
            "shell_session_send" -> listOf(params.optString("cmd"))
            "shell_parallel" -> {
                val arr = commandsArray(params)
                val list = ArrayList<String>()
                if (arr != null) {
                    for (i in 0 until minOf(arr.length(), 5)) {
                        when (val item = arr.opt(i)) {
                            is String -> list += item
                            is JSONObject -> list += item.optString("cmd")
                        }
                    }
                }
                list
            }
            else -> emptyList()
        }
        for (cmd in cmds) {
            for ((regex, label) in DANGEROUS_SHELL) {
                if (regex.containsMatchIn(cmd)) {
                    out += "dangerous shell pattern: $label"
                    break
                }
            }
        }
        if ((name == "shell" || name == "shell_session_open" || name == "shell_parallel") &&
            params.optBoolean("privileged", false)
        ) {
            out += "privileged=true (root/Shizuku execution)"
        }
        if (name == "shell_parallel") {
            val arr = commandsArray(params)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i) as? JSONObject ?: continue
                    if (item.optBoolean("privileged", false)) {
                        out += "privileged=true (root/Shizuku execution)"
                        break
                    }
                }
            }
        }
        if (name == "file_write" && !params.optBoolean("append", false)) {
            out += "replaces existing content at ${params.optString("path").take(160)}"
        }
        if ((name == "file_move" || name == "file_copy") && params.optBoolean("overwrite", false)) {
            out += "overwrite=true may replace ${params.optString("to").take(160)}"
        }
        return out
    }

    private fun previewFor(name: String, params: JSONObject): JSONObject {
        val p = JSONObject(params.toString())
        p.remove("dry_run")
        fun s(key: String): String = p.optString(key)
        return when (name) {
            "shell" -> JSONObject()
                .put("cmd", s("cmd").take(500))
                .put("backend", p.optString("backend", "auto"))
                .put("cwd", p.optString("cwd", ""))
                .put("timeout_ms", p.optLong("timeout_ms", 0L))
                .put("privileged", p.optBoolean("privileged", false))
                .put("background", p.optBoolean("background", false))
                .put("pty", p.optBoolean("pty", false))
            "shell_parallel" -> JSONObject()
                .put("commands", JSONArray().also { out ->
                    val arr = commandsArray(p) ?: JSONArray()
                    for (i in 0 until minOf(arr.length(), 5)) {
                        val item = arr.opt(i)
                        when (item) {
                            is String -> out.put(item.take(300))
                            is JSONObject -> out.put(
                                JSONObject()
                                    .put("cmd", item.optString("cmd").take(300))
                                    .put("backend", item.optString("backend", "auto"))
                                    .put("cwd", item.optString("cwd", ""))
                                    .put("timeout_ms", item.optLong("timeout_ms", 0L))
                                    .put("privileged", item.optBoolean("privileged", false)),
                            )
                        }
                    }
                })
                .put("backend", p.optString("backend", "auto"))
            "shell_session_open" -> JSONObject()
                .put("backend", p.optString("backend", "auto"))
                .put("cwd", p.optString("cwd", ""))
                .put("privileged", p.optBoolean("privileged", false))
            "shell_session_send" -> JSONObject()
                .put("id", s("id"))
                .put("cmd", s("cmd").take(500))
            "file_write" -> JSONObject()
                .put("path", s("path"))
                .put("append", p.optBoolean("append", false))
                .put("chars", s("content").length)
                .put("content_preview", s("content").take(120))
            "file_move", "file_copy" -> JSONObject()
                .put("from", s("from"))
                .put("to", s("to"))
                .put("overwrite", p.optBoolean("overwrite", false))
            "input_text" -> JSONObject()
                .put("text", "<${s("text").length} chars>")
                .put("chars", s("text").length)
                .put("clear", p.optBoolean("clear", false))
                .put("ime_action", s("ime_action"))
                .put("target", targetOf(p, skipText = true))
            "paste_text" -> JSONObject()
                .put("text", "<${s("text").length} chars>")
                .put("chars", s("text").length)
                .put("target", targetOf(p, skipText = true))
            "clipboard_set" -> JSONObject()
                .put("text", "<${s("text").length} chars>")
                .put("chars", s("text").length)
            "mcp_install" -> JSONObject()
                .put("name", s("name"))
                .put("url", com.lldroid.agent.mcp.client.McpRedaction.redactUrl(s("url")))
                .put("display_name", s("display_name"))
                .put("auth_token", if (s("auth_token").isNotBlank() || s("token").isNotBlank()) "***" else "")
                .put("reset", p.optBoolean("reset", false))
            "tap" -> JSONObject()
                .put("target", targetOf(p))
            "ask_user" -> JSONObject()
                .put("question", s("question").take(300))
                .put("options", p.optJSONArray("options")?.length() ?: 0)
                .put("secret", p.optBoolean("secret", false))
            "memory_save" -> JSONObject()
                .put("text_preview", s("text").take(120))
                .put("tags", p.optJSONArray("tags")?.length() ?: 0)
                .put("pinned", p.optBoolean("pinned", false))
            "web_search" -> JSONObject()
                .put("query", s("query").take(300))
                .put("max_results", p.optInt("max_results", 0))
            "webfetch" -> JSONObject()
                .put("url", s("url").take(500))
                .put("html", p.optBoolean("html", false))
            "see_file" -> JSONObject()
                .put("path", s("path"))
                .put("question", s("question").take(250))
            "launch_app" -> JSONObject().put("package", s("package"))
            else -> p
        }
    }

    private fun targetOf(p: JSONObject, skipText: Boolean = false): JSONObject {
        val out = JSONObject()
        if (p.has("node")) out.put("node", p.opt("node"))
        if (!skipText && p.optString("text").isNotBlank()) out.put("text", p.optString("text"))
        if (p.optString("label").isNotBlank()) out.put("label", p.optString("label"))
        if (p.optString("rid").isNotBlank()) out.put("rid", p.optString("rid"))
        if (p.has("x")) out.put("x", p.opt("x"))
        if (p.has("y")) out.put("y", p.opt("y"))
        return out
    }
}
