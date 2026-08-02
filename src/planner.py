# ruff: noqa: F821
"""Agent loop planner — coordinates observe-decide-execute-verify cycle."""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .config import Config
    from .environment import Environment
    from .executor import Executor
    from .guard import Guard
    from .llm_client import LLMClient
    from .ui_parser import UIParser


@dataclass
class PlanResult:
    success: bool
    task: str
    steps_completed: int = 0
    total_duration_ms: float = 0.0
    final_state: str = ""
    error: str | None = None
    context = None


class Planner:
    def __init__(
        self,
        config: Config,
        env: Environment,
        llm: LLMClient,
        executor: Executor,
        ui_parser: UIParser,
        guard: Guard,
    ) -> None:
        self._config = config
        self._env = env
        self._llm = llm
        self._executor = executor
        self._ui_parser = ui_parser
        self._guard = guard

    async def run(self, task: str) -> PlanResult:
        raise NotImplementedError

    def format_result(self, result: PlanResult) -> str:
        raise NotImplementedError
