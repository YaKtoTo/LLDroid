"""Checkpoint — save and restore agent state."""

from __future__ import annotations

import json
import logging
import time
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .context import Context

logger = logging.getLogger(__name__)

CHECKPOINT_DIR = Path("checkpoints")


class CheckpointManager:
    def __init__(self, checkpoint_dir: str | None = None) -> None:
        self._dir = Path(checkpoint_dir or CHECKPOINT_DIR)
        self._dir.mkdir(parents=True, exist_ok=True)

    def save(self, ctx: Context, task_id: str | None = None) -> str:
        tid = task_id or str(int(time.time()))
        path = self._dir / f"checkpoint_{tid}.json"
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
        path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        logger.info("Checkpoint saved: %s (%d steps)", path, len(ctx.steps))
        return str(path)

    def load(self, task_id: str) -> dict[str, object] | None:
        path = self._dir / f"checkpoint_{task_id}.json"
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
        for f in files[:-max_keep]:
            f.unlink()
            logger.debug("Removed old checkpoint: %s", f)
