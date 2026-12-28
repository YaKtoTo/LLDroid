# ruff: noqa: F821
"""Task context — stores history, screens, and builds LLM messages."""

from __future__ import annotations

import base64
import json
import time
from dataclasses import dataclass, field
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .executor import Action, ActionResult
    from .ui_parser import Screen, UIParser

MAX_HISTORY_STEPS = 10
MAX_SCREEN_ELEMENTS = 50

_ACTIONS = (
    "tap|swipe|long_press|input_text|press_key|"
    "launch_app|wait|screenshot|shell|done|fail"
)

_SYSTEM_HEADER = f"""You are an Android automation agent. You control a mobile device.
You receive a task, current screen state (UI tree), and action history.

Respond ONLY with a valid JSON object containing an action:
{{
  "action": "<{_ACTIONS}>",
  "params": {{ ... }}
}}

Available actions:
- tap: {{"x": int, "y": int}} — tap at coordinates
- swipe: {{"x1": int, "y1": int, "x2": int, "y2": int, "duration_ms": int}} — swipe
- long_press: {{"x": int, "y": int, "duration_ms": int}} — long press
- input_text: {{"text": str}} — type text into focused field
- press_key: {{"key": "BACK|HOME|ENTER|RECENT"}} — system key
- launch_app: {{"package": str}} — launch app by package name
- wait: {{"ms": int}} — wait milliseconds
- screenshot: {{}} — take a screenshot
- shell: {{"command": str}} — execute shell command
- done: {{"summary": str}} — mark task as completed
- fail: {{"reason": str}} — report impossible task

Rules:
- If the last step failed, try a different approach
- Verify screen changes after actions
- Use the element index numbers [N] when referencing UI elements
- Coordinates are in the center(x,y) field of each element
- screenshot action saves the image automatically — no need to verify or repeat it
- Call done when the task is fully complete"""

SYSTEM_PROMPT = _SYSTEM_HEADER


@dataclass
class StepRecord:
    step_number: int
    action: Action
    result: ActionResult
    screen_before: Screen | None = None
    screen_after: Screen | None = None
    timestamp: float = field(default_factory=time.time)
    error: str | None = None

    def __post_init__(self) -> None:
        if self.result.error:
            self.error = self.result.error


@dataclass
class Context:
    task: str
    steps: list[StepRecord] = field(default_factory=list)
    current_screen: Screen | None = None
    current_screenshot: bytes | None = None
    step_number: int = 0
    max_steps: int = 30

    def add_step(self, record: StepRecord) -> None:
        self.steps.append(record)
        self.step_number = record.step_number

    def update_screen(self, screen: Screen) -> None:
        self.current_screen = screen

    def update_screenshot(self, data: bytes) -> None:
        self.current_screenshot = data

    def to_llm_messages(self, ui_parser: UIParser) -> list[dict[str, object]]:
        messages: list[dict[str, object]] = [
            {"role": "system", "content": SYSTEM_PROMPT},
        ]

        task_content = f"TASK: {self.task}\n"
        task_content += f"Step {self._next_step()}/{self.max_steps}\n\n"

        if self.current_screen:
            screen_text = ui_parser.to_llm_context(
                self.current_screen, max_elements=MAX_SCREEN_ELEMENTS
            )
            task_content += f"CURRENT SCREEN:\n{screen_text}\n"

        history_text = self._format_history(ui_parser)
        if history_text:
            task_content += f"\nPREVIOUS STEPS:\n{history_text}"

        messages.append({"role": "user", "content": task_content})
        return messages

    def to_llm_messages_with_vision(
        self,
        ui_parser: UIParser,
        screenshot: bytes | None = None,
    ) -> list[dict[str, object]]:
        messages = self.to_llm_messages(ui_parser)
        image_data = screenshot if screenshot is not None else self.current_screenshot

        if image_data:
            screenshot_b64 = base64.b64encode(image_data).decode("ascii")
            last_msg = messages[-1]
            if isinstance(last_msg.get("content"), str):
                last_msg["content"] = [
                    {"type": "text", "text": last_msg["content"]},
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:image/png;base64,{screenshot_b64}"},
                    },
                ]

        return messages

    def is_task_complete(self) -> bool:
        if not self.steps:
            return False
        last_action = self.steps[-1].action.action
        return last_action in ("done", "fail")

    def is_success(self) -> bool:
        if not self.steps:
            return False
        last_action = self.steps[-1].action.action
        return last_action == "done"

    def get_error_context(self) -> str:
        errors: list[str] = []
        for step in self.steps[-5:]:
            if step.error:
                errors.append(f"Step {step.step_number}: {step.error}")
        if not errors:
            return "No errors recorded."
        return "\n".join(errors)

    def get_last_action(self) -> Action | None:
        if not self.steps:
            return None
        return self.steps[-1].action

    def get_last_result(self) -> ActionResult | None:
        if not self.steps:
            return None
        return self.steps[-1].result

    def _next_step(self) -> int:
        return len(self.steps) + 1

    def _format_history(self, ui_parser: UIParser) -> str:
        recent = self.steps[-MAX_HISTORY_STEPS:]
        if not recent:
            return ""

        lines: list[str] = []
        for step in recent:
            params = json.dumps(step.action.params, ensure_ascii=False)
            status = "OK" if step.result.success else f"FAIL: {step.error}"
            extra = ""
            if step.action.action == "screenshot" and step.result.screenshot_after:
                extra = f" (saved {len(step.result.screenshot_after)} bytes)"
            lines.append(
                f"  Step {step.step_number}: {step.action.action}({params}) → {status}{extra}"
            )
        return "\n".join(lines)
