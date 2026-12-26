package com.lldroid.agent.mcp

/**
 * Шаблон Agent Skill для MCP-клиентов (Claude Desktop/Cursor/др.).
 * Полный Markdown также лежит в `assets/mcp/agent-skill.md`.
 */
object McpAgentSkill {
    const val ASSET_PATH = "mcp/agent-skill.md"
    const val DEFAULT_ENDPOINT = "http://127.0.0.1:8765/mcp"
    const val DEFAULT_STATUS_ENDPOINT = "http://127.0.0.1:8765"

    private val TEMPLATE = """
# LLDroid Android MCP

Connect to the LLDroid Android device bridge over MCP (JSON-RPC 2.0, LACP 0.1).

## Connection

- MCP endpoint: `{{ENDPOINT}}` (POST JSON-RPC 2.0; `initialize`, `tools/list`, `tools/call`).
- Status endpoint: `{{STATUS_ENDPOINT}}` (`/health`, `/run`, `/daemon`, `/status`, `/doctor`).
- Auth: send `{{AUTH_HEADER}}` on every request except `/health`.
- Keep requests small; all errors are structured JSON: `{"ok":false,"error":{"code","reason","hint","retryable"}}`.

## Tools

{{TOOLS}}

## Workflow

1. Call `doctor` if connectivity or accessibility is uncertain.
2. Call `ui_snapshot` to get a fresh `snapshotId` and the current UI tree.
3. Call `tap`, `launch_app` or `shell_readonly` with that fresh `snapshotId`.
4. Repeat `ui_snapshot` after every UI change; stale snapshot ids fail with `SNAPSHOT_STALE`.
5. Call `stop` to halt the active agent run and/or connector.

## Safety

- Only the allow-listed tools listed above are available; others return `FORBIDDEN`.
- `shell_readonly` accepts only a single allow-listed read-only command (no shell operators, no root).
- Respect confirmation prompts shown on the Android device for sensitive actions.
- On `429`/`RATE_LIMITED` or `TIMEOUT`, wait and retry only if the action is safe.
"""

    fun render(
        endpoint: String = DEFAULT_ENDPOINT,
        statusEndpoint: String = DEFAULT_STATUS_ENDPOINT,
        authRequired: Boolean = true,
        tools: List<McpToolSpec> = McpToolCatalog.tools,
    ): String {
        val authHeader = if (authRequired) {
            "Authorization: Bearer <token> (or X-LLDroid-Token: <token>)"
        } else {
            "no auth header (auth is disabled)"
        }
        val toolLines = tools.joinToString("\n") { tool ->
            val schema = tool.inputSchema.toString()
            "- **${tool.name}** — ${tool.description} Input schema: `$schema`"
        }
        return TEMPLATE
            .replace("{{ENDPOINT}}", endpoint)
            .replace("{{STATUS_ENDPOINT}}", statusEndpoint)
            .replace("{{AUTH_HEADER}}", authHeader)
            .replace("{{TOOLS}}", toolLines)
            .trimStart()
    }
}
