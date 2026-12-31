package com.lldroid.agent

import com.lldroid.agent.mcp.client.McpConfigCodec
import com.lldroid.agent.mcp.client.McpProtocol
import com.lldroid.agent.mcp.client.McpRedaction
import com.lldroid.agent.mcp.client.McpServerConfig
import com.lldroid.agent.mcp.client.McpServerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Инструменты агента для самостоятельной установки/удаления MCP-серверов и
 * локальных скиллов (аналог CLI-команд на ПК).
 */
object ExtensionTools {
    suspend fun execute(action: String, params: JSONObject): JSONObject = when (action) {
        "mcp_install" -> installMcp(params)
        "mcp_remove" -> removeMcp(params)
        "skill_install" -> installSkill(params)
        "skill_remove" -> removeSkill(params)
        else -> error("UNKNOWN_ACTION", "Unknown extension action: $action")
    }

    private fun JSONObject.text(key: String, def: String = ""): String =
        if (isNull(key)) def else optString(key, def)

    private fun error(code: String, message: String, hint: String = ""): JSONObject =
        JSONObject()
            .put("ok", false)
            .put(
                "error",
                JSONObject()
                    .put("code", code)
                    .put("reason", message)
                    .put("hint", hint)
                    .put("retryable", false),
            )

    private suspend fun installMcp(params: JSONObject): JSONObject {
        val name = params.text("name").trim()
        val url = params.text("url").trim()
        if (name.isEmpty() || url.isEmpty()) {
            return error("INVALID_PARAMS", "name and url are required", "Pass name and url.")
        }
        if (SettingsManager.mcpConfigCorrupted && !params.optBoolean("reset", false)) {
            return error(
                "INVALID_CONFIG",
                "MCP config could not be decrypted (Keystore error)",
                "Config is corrupted: pass reset=true to replace it, or reset it in Settings → MCP.",
            )
        }
        val list = if (SettingsManager.mcpConfigCorrupted) {
            emptyList()
        } else {
            McpConfigCodec.decodeSafe(SettingsManager.mcpServersJson).getOrElse {
                if (params.optBoolean("reset", false)) {
                    emptyList()
                } else {
                    return error(
                        "INVALID_CONFIG",
                        it.message ?: "Existing MCP config is invalid",
                        "Config is corrupted: pass reset=true to replace it, or reset it in Settings → MCP.",
                    )
                }
            }
        }
        val existing = list.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val tokenProvided =
            (params.has("auth_token") && !params.isNull("auth_token")) ||
                (params.has("token") && !params.isNull("token"))
        val token = params.text("auth_token", params.text("token", "")).trim()
            .ifBlank { null }
        val displayName = params.text("display_name").trim()
            .ifBlank { existing?.displayName ?: name }
        val preserveToken = existing != null && !tokenProvided && existing.url == url
        val updated = existing?.copy(
            url = url,
            displayName = displayName,
            authToken = when {
                tokenProvided -> token
                preserveToken -> existing.authToken
                else -> null
            },
            headers = if (preserveToken) existing.headers else emptyMap(),
            enabled = true,
        ) ?: McpServerConfig(
            name = name,
            url = url,
            displayName = displayName,
            authToken = token,
            enabled = true,
            headers = emptyMap(),
            allowedTools = emptyList(),
            timeoutMs = McpServerConfig.DEFAULT_TIMEOUT_MS,
            maxRetries = McpServerConfig.DEFAULT_MAX_RETRIES,
            protocolVersion = McpProtocol.VERSION_2025_06_18,
        )
        val canonicalName = existing?.name ?: name
        val next = list.filter { !it.name.equals(canonicalName, ignoreCase = true) } + updated
        val encoded = McpConfigCodec.encode(next)
        McpConfigCodec.decodeSafe(encoded).onFailure {
            return error("INVALID_CONFIG", it.message ?: "MCP config validation failed")
        }
        SettingsManager.mcpServersJson = encoded
        McpRuntime.reload()
        val manager = McpRuntime.manager()
        val connectError = try {
            manager?.connect(canonicalName)
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
        val ui = manager?.snapshot()?.server(canonicalName)
        val connected = connectError == null && ui?.status == McpServerStatus.READY
        val tools = JSONArray()
        ui?.tools?.filter { it.allowed }?.forEach { tools.put(it.name) }
        return JSONObject()
            .put("ok", true)
            .put("name", canonicalName)
            .put("url", McpRedaction.redactUrl(url))
            .put("connected", connected)
            .put("status", (ui?.status ?: McpServerStatus.IDLE).name)
            .put("tools", tools)
            .apply {
                if (!connected) {
                    val msg = connectError?.message
                        ?: ui?.errorMessage
                        ?: "Installed, but connection is not ready yet"
                    put("warning", msg.take(500))
                }
            }
    }

    private suspend fun removeMcp(params: JSONObject): JSONObject {
        val name = params.text("name").trim()
        if (name.isEmpty()) return error("INVALID_PARAMS", "name is required", "Pass server name.")
        if (SettingsManager.mcpConfigCorrupted) {
            return error(
                "INVALID_CONFIG",
                "MCP config could not be decrypted (Keystore error)",
                "Reset the MCP config in Settings → MCP.",
            )
        }
        val list = McpConfigCodec.decodeSafe(SettingsManager.mcpServersJson).getOrElse {
            return error("INVALID_CONFIG", it.message ?: "Existing MCP config is invalid")
        }
        val next = list.filter { !it.name.equals(name, ignoreCase = true) }
        if (next.size == list.size) {
            return error("NOT_FOUND", "MCP server '$name' is not configured")
        }
        SettingsManager.mcpServersJson = McpConfigCodec.encode(next)
        McpRuntime.reload()
        return JSONObject().put("ok", true).put("removed", name)
    }

    private suspend fun installSkill(params: JSONObject): JSONObject {
        val repo = SkillsRuntime.repository()
            ?: return error(
                "SKILLS_UNAVAILABLE",
                "Skills storage is not initialized",
                "Restart the app or open Settings once and retry.",
            )
        val url = params.text("url").trim()
        val path = params.text("path").trim()
        val text = params.text("text", "")
        val rawFilename = params.text("filename", "").trim()
        val filename = rawFilename.ifBlank {
            if (text.trimStart('\uFEFF', ' ', '\t', '\n', '\r').startsWith("{")) {
                "skill.json"
            } else {
                "SKILL.md"
            }
        }
        val overwrite = params.optBoolean("overwrite", false)
        if (url.isEmpty() && path.isEmpty() && text.isBlank()) {
            return error(
                "INVALID_PARAMS",
                "Pass url, path or text",
                "url: download a skill; path: import a local file; text: inline SKILL.md/JSON.",
            )
        }
        val result = withContext(Dispatchers.IO) {
            when {
                url.isNotEmpty() -> repo.importFromUrl(url, overwrite = overwrite)
                path.isNotEmpty() -> {
                    val file = File(path)
                    if (!file.isAbsolute) {
                        SkillImportResult(
                            skill = null,
                            error = SkillError(
                                "INVALID_PARAMS",
                                "path must be absolute (for example /sdcard/Download/skill.zip)",
                            ),
                        )
                    } else {
                        repo.importFromFile(file, overwrite = overwrite)
                    }
                }
                else -> repo.importPackage(
                    text.toByteArray(Charsets.UTF_8),
                    filename,
                    overwrite = overwrite,
                )
            }
        }
        val skill = result.skill
        if (!result.ok || skill == null) {
            val e = result.error
            return error(
                e?.code ?: "IMPORT_FAILED",
                e?.reason ?: "Skill import failed",
                e?.hint.orEmpty(),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("name", skill.name)
            .put("description", skill.description)
            .put("version", skill.version)
            .put("resources", JSONArray(skill.resources))
    }

    private suspend fun removeSkill(params: JSONObject): JSONObject {
        val name = params.text("name").trim()
        if (name.isEmpty()) return error("INVALID_PARAMS", "name is required", "Pass skill name.")
        val repo = SkillsRuntime.repository()
            ?: return error("SKILLS_UNAVAILABLE", "Skills storage is not initialized")
        val removed = withContext(Dispatchers.IO) { repo.delete(name) }
        if (!removed) return error("NOT_FOUND", "Skill '$name' not found")
        return JSONObject().put("ok", true).put("removed", name)
    }
}
