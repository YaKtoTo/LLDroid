# ruff: noqa: F821
"""Screen capture — screenshots and UI dumps via ADB."""

from __future__ import annotations

from typing import TYPE_CHECKING

from .ui_parser import Screen, UIParser

if TYPE_CHECKING:
    from .environment import Environment


class ScreenCapture:
    def __init__(self, env: Environment, ui_parser: UIParser) -> None:
        self._env = env
        self._ui_parser = ui_parser

    async def capture_ui(self) -> Screen:
        raise NotImplementedError

    async def capture_screenshot(self) -> bytes:
        raise NotImplementedError

    async def capture_all(self) -> tuple[Screen, bytes]:
        raise NotImplementedError
