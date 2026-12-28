"""Action models and command executor - translates LLM actions to ADB commands."""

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

MAX_COORD = 100_000
MAX_DURATION_MS = 60_000
_PACKAGE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$")
_ACTIVITY_RE = re.compile(
    r"^(?:[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)*)?\.?[A-Za-z0-9_$]+$",
)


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


def _require_int(value: object, name: str, *, minimum: int = 0, maximum: int = MAX_COORD) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{name} must be an integer, got {type(value).__name__}")
    if value < minimum or value > maximum:
        raise ValueError(f"{name} out of range [{minimum}, {maximum}]: {value}")
    return value


def _require_str(value: object, name: str) -> str:
    if not isinstance(value, str):
        raise ValueError(f"{name} must be a string")
    return value


def _validate_package(package: object) -> str:
    pkg = _require_str(package, "package")
    if not _PACKAGE_RE.match(pkg):
        raise ValueError(f"Invalid Android package name: {pkg!r}")
    return pkg


def _validate_activity(activity: object) -> str:
    act = _require_str(activity, "activity")
    if not _ACTIVITY_RE.match(act):
        raise ValueError(f"Invalid Android activity name: {act!r}")
    return act


class Executor:
    def __init__(self, env: Environment) -> None:
        self._env = env

    async def execute(self, action: Action, timeout: int = 10) -> ActionResult:
        method_name = action.action
        if method_name not in (
            "tap", "swipe", "long_press", "input_text", "press_key",
            "launch_app", "wait", "screenshot", "shell", "done", "fail",
        ):
            return ActionResult(
                success=False,
                action=action,
                error=f"Unknown action type: {action.action}",
            )
        handler = getattr(self, method_name, None)
        if handler is None:
            return ActionResult(
                success=False,
                action=action,
                error=f"Unknown action type: {action.action}",
            )
        try:
            params = dict(action.params)
            # Таймаут шага — не пользовательский параметр: LLM не должна
            # обходить STEP_TIMEOUT_SECONDS через params.timeout.
            params["timeout"] = timeout
            return cast(ActionResult, await handler(**params))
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
            px = _require_int(x, "x")
            py = _require_int(y, "y")
            await asyncio.to_thread(self._env.exec_adb, f"input tap {px} {py}", timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Tap (%d, %d) - OK (%.0fms)", px, py, duration)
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
            sx1 = _require_int(x1, "x1")
            sy1 = _require_int(y1, "y1")
            sx2 = _require_int(x2, "x2")
            sy2 = _require_int(y2, "y2")
            dur = _require_int(duration_ms, "duration_ms", maximum=MAX_DURATION_MS)
            await asyncio.to_thread(
                self._env.exec_adb,
                f"input swipe {sx1} {sy1} {sx2} {sy2} {dur}",
                timeout,
            )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Swipe (%d,%d)->(%d,%d) - OK (%.0fms)", sx1, sy1, sx2, sy2, duration)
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
            px = _require_int(x, "x")
            py = _require_int(y, "y")
            dur = _require_int(duration_ms, "duration_ms", maximum=MAX_DURATION_MS)
            await asyncio.to_thread(
                self._env.exec_adb,
                f"input swipe {px} {py} {px} {py} {dur}",
                timeout,
            )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Long press (%d,%d) - OK (%.0fms)", px, py, duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def input_text(self, text: str, timeout: int = 10) -> ActionResult:
        action = Action(action="input_text", params={"text": text})
        start = time.perf_counter()
        try:
            value = _require_str(text, "text")
            escaped = _escape_text(value)
            await asyncio.to_thread(
                self._env.exec_adb, f'input text "{escaped}"', timeout,
            )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Input text (%d chars) - OK (%.0fms)", len(value), duration)
            return ActionResult(success=True, action=action, duration_ms=duration)
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def press_key(self, key: str, timeout: int = 10) -> ActionResult:
        action = Action(action="press_key", params={"key": key})
        start = time.perf_counter()
        try:
            key_name = _require_str(key, "key").upper()
            keycode = KEYCODE_MAP.get(key_name, -1)
            if keycode < 0:
                return ActionResult(
                    success=False, action=action,
                    error=f"Unknown key: {key}. Available: {', '.join(KEYCODE_MAP)}",
                )
            await asyncio.to_thread(self._env.exec_adb, f"input keyevent {keycode}", timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Press key %s (%d) - OK (%.0fms)", key, keycode, duration)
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
            pkg = _validate_package(package)
            if activity:
                act = _validate_activity(activity)
                output = await asyncio.to_thread(
                    self._env.exec_adb, f"am start -n {pkg}/{act}", timeout,
                )
            else:
                output = await asyncio.to_thread(
                    self._env.exec_adb,
                    f"monkey -p {pkg} -c android.intent.category.LAUNCHER 1",
                    timeout,
                )
            failure = _launch_error(output)
            if failure:
                duration = (time.perf_counter() - start) * 1000
                return ActionResult(
                    success=False, action=action, output=output or "",
                    error=failure, duration_ms=duration,
                )
            duration = (time.perf_counter() - start) * 1000
            logger.info("Launch app %s - OK (%.0fms)", pkg, duration)
            return ActionResult(
                success=True, action=action, output=output or "", duration_ms=duration,
            )
        except Exception as e:
            duration = (time.perf_counter() - start) * 1000
            return ActionResult(success=False, action=action, error=str(e), duration_ms=duration)

    async def wait(self, ms: int, timeout: int | None = None) -> ActionResult:
        action = Action(action="wait", params={"ms": ms})
        start = time.perf_counter()
        try:
            delay = _require_int(ms, "ms", maximum=MAX_DURATION_MS)
        except ValueError as e:
            return ActionResult(success=False, action=action, error=str(e))
        await asyncio.sleep(delay / 1000)
        duration = (time.perf_counter() - start) * 1000
        logger.info("Wait %dms - done (%.0fms)", delay, duration)
        return ActionResult(success=True, action=action, duration_ms=duration)

    async def screenshot(self, timeout: int = 10) -> ActionResult:
        action = Action(action="screenshot")
        start = time.perf_counter()
        try:
            data = await asyncio.to_thread(self._env.get_screenshot)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Screenshot - OK (%.0fms)", duration)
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
            cmd = _require_str(command, "command")
            result = await asyncio.to_thread(self._env.run_shell, cmd, timeout)
            duration = (time.perf_counter() - start) * 1000
            logger.info("Shell: %s - exit %d (%.0fms)", cmd, result.returncode, duration)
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


def _launch_error(output: str | None) -> str | None:
    text = (output or "").strip()
    if not text:
        return None
    lowered = text.lower()
    markers = (
        "error:",
        "error type",
        "exception",
        "no activities found",
        "does not exist",
        "unable to resolve intent",
        "monkey aborted",
        "permission denial",
    )
    for marker in markers:
        if marker in lowered:
            return text.splitlines()[0][:500]
    return None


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
