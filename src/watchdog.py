"""Watchdog — monitors agent loop for hung or runaway steps."""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Callable
from typing import Any

logger = logging.getLogger(__name__)

DEFAULT_TIMEOUT_SECONDS = 60


class Watchdog:
    def __init__(self, timeout_seconds: float = DEFAULT_TIMEOUT_SECONDS) -> None:
        self._timeout = timeout_seconds
        self._last_ping = time.monotonic()
        self._running = False
        self._on_timeout: Callable[[], None] | None = None

    def ping(self) -> None:
        self._last_ping = time.monotonic()

    def on_timeout(self, callback: Callable[[], None]) -> None:
        self._on_timeout = callback

    async def start(self) -> None:
        self._running = True
        self.ping()
        while self._running:
            await asyncio.sleep(5)
            elapsed = time.monotonic() - self._last_ping
            if elapsed > self._timeout:
                logger.error(
                    "Watchdog timeout! Last ping %.1fs ago (limit %.1fs)",
                    elapsed, self._timeout,
                )
                if self._on_timeout:
                    self._on_timeout()
                self.ping()

    @property
    def timeout(self) -> float:
        return self._timeout

    def stop(self) -> None:
        self._running = False


def with_watchdog(
    watchdog: Watchdog,
    timeout_exception: type[Exception] = asyncio.TimeoutError,
) -> Callable[[Callable[..., Any]], Callable[..., Any]]:
    def decorator(func: Callable[..., Any]) -> Callable[..., Any]:
        async def wrapper(*args: Any, **kwargs: Any) -> Any:
            watchdog.ping()
            try:
                result = await asyncio.wait_for(func(*args, **kwargs), timeout=watchdog.timeout)
            except TimeoutError:
                if timeout_exception is TimeoutError:
                    raise
                raise timeout_exception(
                    f"Watchdog timeout after {watchdog.timeout:.1f}s",
                ) from None
            watchdog.ping()
            return result
        return wrapper
    return decorator

