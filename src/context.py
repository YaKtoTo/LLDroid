"""Task context — stores history, screens, and builds LLM messages."""

from dataclasses import dataclass, field

from .executor import Action, ActionResult
from .ui_parser import Screen


@dataclass
class StepRecord:
    step_number: int
    action: Action
    result: ActionResult
    screen_before: Screen | None = None
    screen_after: Screen | None = None
    timestamp: float = 0.0
    error: str | None = None


@dataclass
class Context:
    task: str
    steps: list[StepRecord] = field(default_factory=list)
    current_screen: Screen | None = None
    current_screenshot: bytes | None = None
    step_number: int = 0

    def add_step(self, record: StepRecord) -> None:
        raise NotImplementedError

    def update_screen(self, screen: Screen) -> None:
        raise NotImplementedError

    def to_llm_messages(self) -> list[dict[str, object]]:
        raise NotImplementedError

    def is_task_complete(self) -> bool:
        raise NotImplementedError

    def get_error_context(self) -> str:
        raise NotImplementedError
