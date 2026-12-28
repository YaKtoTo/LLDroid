"""Structured JSON logging and metrics collector."""

from __future__ import annotations

import json
import logging
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)


class Metrics:
    def __init__(self) -> None:
        self._tasks_total = 0
        self._tasks_success = 0
        self._tasks_failed = 0
        self._steps_total = 0
        self._total_duration_ms: float = 0.0
        self._actions: dict[str, int] = defaultdict(int)
        self._tokens: dict[str, int] = defaultdict(int)
        self._confirmations: dict[str, int] = defaultdict(int)
        self._errors: list[dict[str, object]] = []

    def record_task(self, success: bool, steps: int, duration_ms: float) -> None:
        self._tasks_total += 1
        if success:
            self._tasks_success += 1
        else:
            self._tasks_failed += 1
        self._steps_total += steps
        self._total_duration_ms += duration_ms

    def record_action(self, action: str) -> None:
        self._actions[action] += 1

    def record_tokens(self, kind: str, count: int) -> None:
        self._tokens[kind] += count

    def record_confirmation(self, level: str, allowed: bool) -> None:
        key = f"level={level},allowed={allowed}"
        self._confirmations[key] += 1

    def record_error(self, error: str, context: str = "") -> None:
        self._errors.append({"ts": time.time(), "error": error, "context": context})
        if len(self._errors) > 100:
            self._errors = self._errors[-50:]

    def snapshot(self) -> dict[str, object]:
        avg_duration = self._total_duration_ms / max(self._tasks_total, 1)
        avg_steps = self._steps_total / max(self._tasks_total, 1)
        return {
            "tasks_total": self._tasks_total,
            "tasks_success": self._tasks_success,
            "tasks_failed": self._tasks_failed,
            "steps_total": self._steps_total,
            "avg_duration_ms": round(avg_duration, 1),
            "avg_steps": round(avg_steps, 1),
            "actions": dict(self._actions),
            "tokens": dict(self._tokens),
            "confirmations": dict(self._confirmations),
            "recent_errors": self._errors[-5:],
            "timestamp": time.time(),
        }

    def as_prometheus(self) -> str:
        s = self.snapshot()
        lines = [
            "# HELP lldroid_tasks_total Total tasks executed",
            "# TYPE lldroid_tasks_total counter",
            f"lldroid_tasks_total {self._tasks_total}",
            "# HELP lldroid_tasks_success Successful tasks",
            "# TYPE lldroid_tasks_success counter",
            f"lldroid_tasks_success {self._tasks_success}",
            "# HELP lldroid_tasks_failed Failed tasks",
            "# TYPE lldroid_tasks_failed counter",
            f"lldroid_tasks_failed {self._tasks_failed}",
            "# HELP lldroid_steps_total Total steps executed",
            "# TYPE lldroid_steps_total counter",
            f"lldroid_steps_total {self._steps_total}",
            "# HELP lldroid_avg_duration_ms Average task duration",
            "# TYPE lldroid_avg_duration_ms gauge",
            f"lldroid_avg_duration_ms {s['avg_duration_ms']}",
        ]
        return "\n".join(lines)


class StructuredLogger:
    def __init__(self, log_path: str = "structured.log") -> None:
        self._path = Path(log_path)
        self._metrics = Metrics()

    @property
    def metrics(self) -> Metrics:
        return self._metrics

    def log(self, event: str, **kwargs: Any) -> None:
        entry = {"ts": time.time(), "event": event, **kwargs}
        try:
            with open(self._path, "a", encoding="utf-8") as f:
                f.write(json.dumps(entry, ensure_ascii=False) + "\n")
        except OSError as e:
            logger.warning("Failed to write structured log %s: %s", self._path, e)
