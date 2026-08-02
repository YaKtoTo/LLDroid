# ruff: noqa: F821
"""Function calling tools registry for LLM integration."""

from __future__ import annotations

from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .executor import Executor


class ToolsRegistry:
    def __init__(self, executor: Executor) -> None:
        self._executor = executor

    def get_tools_schema(self) -> list[dict[str, object]]:
        raise NotImplementedError

    async def execute_tool(self, name: str, arguments: dict[str, object]) -> dict[str, object]:
        raise NotImplementedError
