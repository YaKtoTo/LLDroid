# ruff: noqa: F821
"""Function calling tools registry for LLM integration."""

from __future__ import annotations

import logging
from typing import TYPE_CHECKING, cast

logger = logging.getLogger(__name__)

if TYPE_CHECKING:
    from .executor import Executor

TOOLS_SCHEMA: list[dict[str, object]] = [
    {
        "type": "function",
        "function": {
            "name": "tap",
            "description": "Tap at screen coordinates (x, y)",
            "parameters": {
                "type": "object",
                "properties": {
                    "x": {"type": "integer", "description": "X coordinate"},
                    "y": {"type": "integer", "description": "Y coordinate"},
                },
                "required": ["x", "y"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "swipe",
            "description": "Swipe (scroll) from (x1,y1) to (x2,y2)",
            "parameters": {
                "type": "object",
                "properties": {
                    "x1": {"type": "integer"},
                    "y1": {"type": "integer"},
                    "x2": {"type": "integer"},
                    "y2": {"type": "integer"},
                    "duration_ms": {"type": "integer", "description": "Default: 300"},
                },
                "required": ["x1", "y1", "x2", "y2"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "long_press",
            "description": "Long press at coordinates",
            "parameters": {
                "type": "object",
                "properties": {
                    "x": {"type": "integer"},
                    "y": {"type": "integer"},
                    "duration_ms": {"type": "integer", "description": "Default: 1000"},
                },
                "required": ["x", "y"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "input_text",
            "description": "Type text into the currently focused input field",
            "parameters": {
                "type": "object",
                "properties": {
                    "text": {"type": "string", "description": "Text to type"},
                },
                "required": ["text"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "press_key",
            "description": "Press a system key",
            "parameters": {
                "type": "object",
                "properties": {
                    "key": {
                        "type": "string",
                        "enum": ["BACK", "HOME", "ENTER", "RECENT"],
                    },
                },
                "required": ["key"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "launch_app",
            "description": "Launch an app by package name",
            "parameters": {
                "type": "object",
                "properties": {
                    "package": {"type": "string", "description": "Android package name"},
                },
                "required": ["package"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "wait",
            "description": "Wait for specified milliseconds",
            "parameters": {
                "type": "object",
                "properties": {
                    "ms": {"type": "integer", "description": "Milliseconds to wait"},
                },
                "required": ["ms"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "screenshot",
            "description": "Take a screenshot of the current screen",
            "parameters": {"type": "object", "properties": {}},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "shell",
            "description": "Execute a shell command on the device",
            "parameters": {
                "type": "object",
                "properties": {
                    "command": {"type": "string", "description": "Shell command"},
                },
                "required": ["command"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "done",
            "description": "Mark the task as successfully completed",
            "parameters": {
                "type": "object",
                "properties": {
                    "summary": {"type": "string"},
                },
                "required": ["summary"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "fail",
            "description": "Report that the task cannot be completed",
            "parameters": {
                "type": "object",
                "properties": {
                    "reason": {"type": "string"},
                },
                "required": ["reason"],
            },
        },
    },
]


def _tool_names() -> frozenset[str]:
    names: set[str] = set()
    for entry in TOOLS_SCHEMA:
        func = entry.get("function")
        if isinstance(func, dict):
            name = func.get("name")
            if isinstance(name, str):
                names.add(name)
    return frozenset(names)


ALLOWED_TOOL_NAMES = _tool_names()


class ToolsRegistry:
    def __init__(self, executor: Executor) -> None:
        self._executor = executor

    def get_tools_schema(self) -> list[dict[str, object]]:
        return TOOLS_SCHEMA

    async def execute_tool(self, name: str, arguments: dict[str, object]) -> dict[str, object]:
        if name not in ALLOWED_TOOL_NAMES:
            return {"error": f"Unknown tool: {name}"}
        if not isinstance(arguments, dict):
            return {"error": "Tool arguments must be an object"}
        try:
            from .executor import Action, ActionType

            if name not in (
                "tap", "swipe", "long_press", "input_text", "press_key",
                "launch_app", "wait", "screenshot", "shell", "done", "fail",
            ):
                return {"error": f"Unknown tool: {name}"}
            action = Action(action=cast(ActionType, name), params=arguments)
            result = await self._executor.execute(action)
        except Exception as e:
            logger.exception("Tool %s failed: %s", name, e)
            return {"success": False, "output": "", "error": str(e), "duration_ms": 0.0}
        return {
            "success": result.success,
            "output": result.output,
            "error": result.error,
            "duration_ms": result.duration_ms,
        }

