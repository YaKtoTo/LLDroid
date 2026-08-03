# ruff: noqa: F821
"""Action models and command executor — translates LLM actions to ADB commands."""

from __future__ import annotations

import asyncio
import logging
import re
import time
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Literal, cast

from pydantic import BaseModel

if TYPE_CHECKING:
    from .environment import Environment

logger = logging.getLogger(__name__)

ActionType = Literal[
    "tap", "swipe", "long_press", "input_text", "press_key",
    "launch_app", "wait", "screenshot", "shell", "done", "fail",
]

KEYCODE_MAP: dict[str, int] = {
    "BACK": 4,
    "HOME": 3,
    "ENTER": 66,
    "RECENT": 187,
    "MENU": 82,
    "VOLUME_UP": 24,
    "VOLUME_DOWN": 25,
    "POWER": 26,
    "CAMERA": 27,
    "CLEAR": 28,
    "TAB": 61,
    "SPACE": 62,
    "DELETE": 67,
    "SEARCH": 84,
    "PASTE": 279,
    "COPY": 278,
    "CUT": 277,
}


class Action(BaseModel):
    action: ActionType
    params: dict[str, object] = field(default_factory=dict)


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
        method_name = action.action
        handler = getattr(self, method_name, None)
        if handler is None:
            return ActionResult(
                success=False,
                action=action,
                error=f"Unknown action type: {action.action}",
            )
        try:
            return cast(ActionResult, await handler(**action.params))
        except Exception as e:
            logger.exception("Action %s failed: %s", action.action, e)
            return ActionResult(
                success=False,
                action=action,
                error=str(e),
            )

    async def tap(self, x: int, y: int, timeout: int = 10) -> ActionResult:
        action = Action(action="tap", params={"x": x, "y": y})
        start = time.perf_counter()
        try:
            self._env.exec_adb(f"input tap {x} {y}", timeout=timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Tap (%d, %d) — OK (%.0fms)", x, y, duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def swipe(
        self,
        x1: int,
        y1: int,
        x2: int,
        y2: int,
        duration_ms: int = 300,
        timeout: int = 10,
    ) -> ActionResult:
        action = Action(action="swipe", params={
            "x1": x1, "y1": y1, "x2": x2, "y2": y2, "duration_ms": duration_ms,
        })
        start = time.perf_counter()
        try:
            self._env.exec_adb(
                f"input swipe {x1} {y1} {x2} {y2} {duration_ms}",
                timeout=timeout,
            )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Swipe (%d,%d)->(%d,%d) — OK (%.0fms)", x1, y1, x2, y2, duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def long_press(
        self, x: int, y: int, duration_ms: int = 1000, timeout: int = 10
    ) -> ActionResult:
        action = Action(action="long_press", params={"x": x, "y": y, "duration_ms": duration_ms})
        start = time.perf_counter()
        try:
            self._env.exec_adb(
                f"input swipe {x} {y} {x} {y} {duration_ms}",
                timeout=timeout,
            )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Long press (%d,%d) — OK (%.0fms)", x, y, duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def input_text(self, text: str, timeout: int = 10) -> ActionResult:
        action = Action(action="input_text", params={"text": text})
        start = time.perf_counter()
        try:
            escaped = _escape_text(text)
            self._env.exec_adb(f'input text "{escaped}"', timeout=timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Input text (%d chars) — OK (%.0fms)", len(text), duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def press_key(self, key: str, timeout: int = 10) -> ActionResult:
        action = Action(action="press_key", params={"key": key})
        start = time.perf_counter()
        try:
            keycode = KEYCODE_MAP.get(key.upper(), -1)
            if keycode < 0:
                return ActionResult(
                    success=False, action=action,
                    error=f"Unknown key: {key}. Available: {', '.join(KEYCODE_MAP)}",
                )
            self._env.exec_adb(f"input keyevent {keycode}", timeout=timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Press key %s (%d) — OK (%.0fms)", key, keycode, duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def launch_app(
        self, package: str, activity: str | None = None, timeout: int = 15
    ) -> ActionResult:
        action = Action(action="launch_app", params={"package": package})
        start = time.perf_counter()
        try:
            if activity:
                self._env.exec_adb(
                    f"am start -n {package}/{activity}", timeout=timeout,
                )
            else:
                self._env.exec_adb(
                    f"monkey -p {package} -c android.intent.category.LAUNCHER 1",
                    timeout=timeout,
                )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Launch app %s — OK (%.0fms)", package, duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def wait(self, ms: int, timeout: int | None = None) -> ActionResult:
        action = Action(action="wait", params={"ms": ms})
        start = time.perf_counter()
        await asyncio.sleep(ms / 1000)
        duration = (time.perf_counter() - start) * 1000
        logger.info("Wait %dms — done (%.0fms)", ms, duration)
        return ActionResult(success=True, action=action, duration_ms=duration)

    async def screenshot(self, timeout: int = 10) -> ActionResult:
        action = Action(action="screenshot")
        start = time.perf_counter()
        try:
            data = self._env.get_screenshot()
            duration = (time.perf_counter() - start) * 1000
            logger.info("Screenshot — OK (%.0fms)", duration)
            return ActionResult(
                success=True, action=action, duration_ms=duration,
                screenshot_after=data,
            )
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def shell(self, command: str, timeout: int = 30) -> ActionResult:
        action = Action(action="shell", params={"command": command})
        start = time.perf_counter()
        try:
            result = self._env.run_shell(command, timeout=timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Shell: %s — exit %d (%.0fms)", command, result.returncode, duration)
            return ActionResult(
                success=result.returncode == 0,
                action=action,
                output=result.stdout,
                error=result.stderr if result.returncode != 0 else None,
                duration_ms=duration,
            )
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def done(self, summary: str = "", timeout: int | None = None) -> ActionResult:
        action = Action(action="done", params={"summary": summary})
        logger.info("Task done: %s", summary)
        return ActionResult(success=True, action=action, output=summary)

    async def fail(self, reason: str = "", timeout: int | None = None) -> ActionResult:
        action = Action(action="fail", params={"reason": reason})
        logger.warning("Task failed: %s", reason)
        return ActionResult(success=False, action=action, error=reason)


def _escape_text(text: str) -> str:
    text = re.sub(r"\\", r"\\\\", text)
    text = text.replace('"', '\\"')
    text = text.replace(" ", "%s")
    text = text.replace("&", "\\&")
    text = text.replace("<", "\\<")
    text = text.replace(">", "\\>")
    text = text.replace("|", "\\|")
    text = text.replace(";", "\\;")
    text = text.replace("$", "\\$")
    text = text.replace("!", "\\!")
    text = text.replace("`", "\\`")
    text = text.replace("(", "\\(")
    text = text.replace(")", "\\)")
    text = text.replace("'", "\\'")
    text = text.replace("\n", " ")
    return text
