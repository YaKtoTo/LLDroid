# ruff: noqa: F821
"""Action models and command executor."""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING

from pydantic import BaseModel

if TYPE_CHECKING:
    from .environment import Environment


class Action(BaseModel):
    action: str
    params: dict[str, object] = {}


@dataclass
class ActionResult:
    success: bool
    action: Action
    output: str = ""
    error: str | None = None
    duration_ms: float = 0.0
    screenshot_before: bytes | None = None
    screenshot_after: bytes | None = None


class Executor:
    def __init__(self, env: Environment) -> None:
        self._env = env

    async def execute(self, action: Action, timeout: int = 10) -> ActionResult:
        raise NotImplementedError

    async def tap(self, x: int, y: int) -> ActionResult:
        raise NotImplementedError

    async def swipe(
        self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300
    ) -> ActionResult:
        raise NotImplementedError

    async def long_press(self, x: int, y: int, duration_ms: int = 1000) -> ActionResult:
        raise NotImplementedError

    async def input_text(self, text: str) -> ActionResult:
        raise NotImplementedError

    async def press_key(self, key: str) -> ActionResult:
        raise NotImplementedError

    async def launch_app(self, package: str, activity: str | None = None) -> ActionResult:
        raise NotImplementedError

    async def wait(self, ms: int) -> ActionResult:
        raise NotImplementedError

    async def run_shell(self, command: str) -> ActionResult:
        raise NotImplementedError
