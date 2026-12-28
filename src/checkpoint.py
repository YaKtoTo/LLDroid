"""Checkpoint - save and restore agent state."""

from __future__ import annotations

import contextlib
import json
import logging
import os
import re
import tempfile
import time
import uuid
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .context import Context

logger = logging.getLogger(__name__)

CHECKPOINT_DIR = Path("checkpoints")
_TASK_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,128}$")


def _validate_task_id(task_id: str) -> str:
    if not isinstance(task_id, str) or not _TASK_ID_RE.match(task_id):
        raise ValueError(
            "task_id must contain only letters, digits, '_' or '-' (1..128 chars)",
        )
    return task_id


class CheckpointManager:
    def __init__(self, checkpoint_dir: str | None = None) -> None:
        self._dir = Path(checkpoint_dir or CHECKPOINT_DIR)
        self._dir.mkdir(parents=True, exist_ok=True)

    def _path_for(self, task_id: str) -> Path:
        safe = _validate_task_id(task_id)
        return self._dir / f"checkpoint_{safe}.json"

    def save(self, ctx: Context, task_id: str | None = None) -> str:
        tid = task_id or f"{int(time.time())}_{uuid.uuid4().hex[:12]}"
        path = self._path_for(tid)
        data = {
            "task": ctx.task,
            "step_number": ctx.step_number,
            "steps": [
                {
                    "step_number": s.step_number,
                    "action": s.action.model_dump(),
                    "success": s.result.success,
                    "error": s.result.error,
                    "duration_ms": s.result.duration_ms,
                }
                for s in ctx.steps
            ],
            "saved_at": time.time(),
        }
        payload = json.dumps(data, ensure_ascii=False, indent=2)
        fd, tmp_name = tempfile.mkstemp(
            prefix=f".{path.name}.", suffix=".tmp", dir=str(self._dir),
        )
        tmp_path = Path(tmp_name)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                handle.write(payload)
                handle.flush()
                os.fsync(handle.fileno())
            os.replace(tmp_path, path)
        except BaseException:
            with contextlib.suppress(OSError):
                tmp_path.unlink()
            raise
        logger.info("Checkpoint saved: %s (%d steps)", path, len(ctx.steps))
        return str(path)

    def load(self, task_id: str) -> dict[str, object] | None:
        try:
            path = self._path_for(task_id)
        except ValueError as e:
            logger.warning("Invalid checkpoint task_id: %s", e)
            return None
        if not path.exists():
            return None
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            logger.info("Checkpoint loaded: %s", path)
            return data  # type: ignore[no-any-return]
        except (json.JSONDecodeError, OSError) as e:
            logger.warning("Failed to load checkpoint %s: %s", path, e)
            return None

    def list_checkpoints(self) -> list[str]:
        files = sorted(
            self._dir.glob("checkpoint_*.json"),
            key=lambda p: p.stat().st_mtime,
            reverse=True,
        )
        return [f.stem.replace("checkpoint_", "") for f in files]

    def cleanup(self, max_keep: int = 20) -> None:
        files = sorted(self._dir.glob("checkpoint_*.json"), key=lambda p: p.stat().st_mtime)
        to_remove = files[:-max_keep] if max_keep > 0 else files
        for f in to_remove:
            with contextlib.suppress(OSError):
                f.unlink()
            logger.debug("Removed old checkpoint: %s", f)
