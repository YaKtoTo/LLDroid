"""Audit log — records every agent action in JSON-lines format."""

from __future__ import annotations

import json
import logging
import time
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .executor import Action, ActionResult

logger = logging.getLogger(__name__)

MAX_LOG_SIZE_BYTES = 10 * 1024 * 1024
MAX_LOG_FILES = 5


class AuditLogger:
    def __init__(self, log_path: str = "audit.log") -> None:
        self._path = Path(log_path)
        self._entries: list[dict[str, object]] = []
        self._flushed_count = 0

    def log_action(
        self,
        action: Action,
        result: ActionResult,
        level: str = "GREEN",
    ) -> None:
        entry = {
            "ts": time.time(),
            "event": "action",
            "action": action.action,
            "params": action.params,
            "success": result.success,
            "level": level,
            "duration_ms": round(result.duration_ms, 1),
            "error": result.error,
        }
        self._entries.append(entry)
        self._maybe_flush()

    def log_event(self, event_type: str, **kwargs: object) -> None:
        entry = {
            "ts": time.time(),
            "event": event_type,
            **kwargs,
        }
        self._entries.append(entry)
        self._maybe_flush()

    def flush(self) -> None:
        if not self._entries:
            return
        try:
            with open(self._path, "a", encoding="utf-8") as f:
                for entry in self._entries:
                    f.write(json.dumps(entry, ensure_ascii=False) + "\n")
            self._flushed_count += len(self._entries)
            self._entries.clear()
            self._rotate_if_needed()
        except OSError as e:
            logger.warning("Failed to write audit log: %s", e)

    def _maybe_flush(self) -> None:
        if len(self._entries) >= 10:
            self.flush()

    def _rotate_if_needed(self) -> None:
        try:
            if self._path.exists() and self._path.stat().st_size > MAX_LOG_SIZE_BYTES:
                for i in range(MAX_LOG_FILES - 1, 0, -1):
                    old = self._path.with_suffix(f".{i}.log")
                    new = self._path.with_suffix(f".{i + 1}.log")
                    if old.exists():
                        old.rename(new)
                backup = self._path.with_suffix(".1.log")
                self._path.rename(backup)
        except OSError:
            pass
