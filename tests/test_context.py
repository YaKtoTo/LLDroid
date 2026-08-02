"""Tests for context module."""

import pytest

from src.context import (
    MAX_HISTORY_STEPS,
    SYSTEM_PROMPT,
    Context,
    StepRecord,
)
from src.executor import Action, ActionResult
from src.ui_parser import UIParser


@pytest.fixture
def ui_parser() -> UIParser:
    return UIParser()


def _make_action(action: str, **params: object) -> Action:
    return Action(action=action, params=dict(params))


def _make_result(success: bool, action: Action, error: str | None = None) -> ActionResult:
    return ActionResult(success=success, action=action, error=error)


class TestStepRecord:
    def test_create(self) -> None:
        action = _make_action("tap", x=100, y=200)
        result = _make_result(True, action)
        record = StepRecord(step_number=1, action=action, result=result)
        assert record.step_number == 1
        assert record.action.action == "tap"
        assert record.error is None

    def test_error_propagated(self) -> None:
        action = _make_action("tap", x=100, y=200)
        result = _make_result(False, action, error="device offline")
        record = StepRecord(step_number=1, action=action, result=result)
        assert record.error == "device offline"


class TestContextBasic:
    def test_empty_context(self) -> None:
        ctx = Context(task="Open Chrome")
        assert ctx.task == "Open Chrome"
        assert ctx.steps == []
        assert ctx.current_screen is None
        assert ctx.step_number == 0

    def test_add_step(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("tap", x=1, y=2)
        result = _make_result(True, action)
        record = StepRecord(step_number=1, action=action, result=result)
        ctx.add_step(record)
        assert len(ctx.steps) == 1
        assert ctx.step_number == 1

    def test_is_complete_with_done(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("done", summary="ok")
        result = _make_result(True, action)
        ctx.add_step(StepRecord(step_number=1, action=action, result=result))
        assert ctx.is_task_complete() is True
        assert ctx.is_success() is True

    def test_is_complete_with_fail(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("fail", reason="cannot")
        result = _make_result(False, action)
        ctx.add_step(StepRecord(step_number=1, action=action, result=result))
        assert ctx.is_task_complete() is True
        assert ctx.is_success() is False

    def test_is_complete_false(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("tap", x=1, y=2)
        result = _make_result(True, action)
        ctx.add_step(StepRecord(step_number=1, action=action, result=result))
        assert ctx.is_task_complete() is False


class TestContextLLMMessages:
    def test_builds_messages(self, ui_parser: UIParser) -> None:
        ctx = Context(task="Open Chrome")
        messages = ctx.to_llm_messages(ui_parser)
        assert len(messages) == 2
        assert messages[0]["role"] == "system"
        assert SYSTEM_PROMPT in str(messages[0]["content"])
        assert messages[1]["role"] == "user"
        assert "Open Chrome" in str(messages[1]["content"])

    def test_includes_screen_info(self, ui_parser: UIParser) -> None:
        from src.ui_parser import Element, Screen
        screen = Screen(
            package="com.test",
            resolution=(1080, 2400),
            elements=[
                Element(
                    index=0, class_name="Button", text="Login",
                    clickable=True, bounds=(100, 200, 300, 400),
                    center=(200, 300),
                ),
            ],
        )
        ctx = Context(task="Login")
        ctx.update_screen(screen)
        messages = ctx.to_llm_messages(ui_parser)
        content = str(messages[1]["content"])
        assert "com.test" in content
        assert "Login" in content

    def test_includes_history(self, ui_parser: UIParser) -> None:
        ctx = Context(task="Test")
        action = _make_action("tap", x=1, y=2)
        result = _make_result(True, action)
        ctx.add_step(StepRecord(step_number=1, action=action, result=result))
        messages = ctx.to_llm_messages(ui_parser)
        content = str(messages[1]["content"])
        assert "PREVIOUS STEPS" in content

    def test_truncates_history(self, ui_parser: UIParser) -> None:
        ctx = Context(task="Test")
        for i in range(MAX_HISTORY_STEPS + 5):
            action = _make_action("tap", x=i, y=i)
            result = _make_result(True, action)
            ctx.add_step(StepRecord(step_number=i + 1, action=action, result=result))
        messages = ctx.to_llm_messages(ui_parser)
        content = str(messages[1]["content"])
        history_steps = [
            line for line in content.split("\n")
            if line.strip().startswith("Step ") and "→" in line
        ]
        assert len(history_steps) <= MAX_HISTORY_STEPS


class TestContextError:
    def test_error_context(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("shell", cmd="bad")
        result = _make_result(False, action, error="command not found")
        ctx.add_step(StepRecord(step_number=1, action=action, result=result))
        error_text = ctx.get_error_context()
        assert "command not found" in error_text

    def test_error_context_empty(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("tap", x=1, y=2)
        result = _make_result(True, action)
        ctx.add_step(StepRecord(step_number=1, action=action, result=result))
        error_text = ctx.get_error_context()
        assert "No errors" in error_text


class TestContextVision:
    def test_vision_messages(self, ui_parser: UIParser) -> None:
        ctx = Context(task="Test")
        ctx.update_screenshot(b"fake_png_data")
        messages = ctx.to_llm_messages_with_vision(ui_parser)
        last_content = messages[-1]["content"]
        assert isinstance(last_content, list)
        assert any(
            item.get("type") == "image_url"
            for item in last_content
            if isinstance(item, dict)
        )

    def test_vision_no_screenshot(self, ui_parser: UIParser) -> None:
        ctx = Context(task="Test")
        messages = ctx.to_llm_messages_with_vision(ui_parser)
        last_content = messages[-1]["content"]
        assert isinstance(last_content, str)


class TestContextHelpers:
    def test_get_last_action(self) -> None:
        ctx = Context(task="Test")
        action = _make_action("tap", x=1, y=2)
        ctx.add_step(StepRecord(
            step_number=1, action=action, result=_make_result(True, action),
        ))
        assert ctx.get_last_action() is action

    def test_get_last_action_empty(self) -> None:
        ctx = Context(task="Test")
        assert ctx.get_last_action() is None

    def test_get_last_result_empty(self) -> None:
        ctx = Context(task="Test")
        assert ctx.get_last_result() is None
