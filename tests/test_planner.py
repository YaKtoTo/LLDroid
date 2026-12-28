"""Tests for planner module — integration tests with MockEnvironment."""

from unittest.mock import AsyncMock

import pytest

from src.config import Config
from src.context import Context
from src.env_mock import MockEnvironment
from src.environment import ShellResult
from src.executor import Executor
from src.guard import Guard
from src.llm_client import LLMResponse
from src.planner import Planner, PlanResult, _extract_json
from src.ui_parser import UIParser


@pytest.fixture
def config() -> Config:
    return Config(
        gemini_api_key="test",
        llm_model="gemini",
        max_steps_per_task=10,
        safety_mode="strict",
    )


@pytest.fixture
def env() -> MockEnvironment:
    return MockEnvironment()


@pytest.fixture
def ui_parser() -> UIParser:
    return UIParser()


@pytest.fixture
def executor(env: MockEnvironment) -> Executor:
    return Executor(env)


@pytest.fixture
def guard() -> Guard:
    return Guard(safety_mode="strict")


@pytest.fixture
def mock_llm() -> AsyncMock:
    return AsyncMock()


@pytest.fixture
def planner(
    config: Config, env: MockEnvironment, mock_llm: AsyncMock,
    executor: Executor, ui_parser: UIParser, guard: Guard,
) -> Planner:
    return Planner(config, env, mock_llm, executor, ui_parser, guard)


def _home_xml() -> str:
    return """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0" bounds="[0,0][1080,2400]">
  <node index="0" text="Chrome" resource-id="com.android.launcher:id/icon"
    class="android.widget.TextView" package="com.android.launcher"
    content-desc="Chrome" clickable="true" enabled="true" focusable="true"
    bounds="[100,300][200,400]"/>
  <node index="1" text="Settings" resource-id="com.android.launcher:id/icon"
    class="android.widget.TextView" package="com.android.launcher"
    content-desc="Settings" clickable="true" enabled="true" focusable="true"
    bounds="[300,300][400,400]"/>
</hierarchy>"""


def _chrome_xml() -> str:
    return """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0" bounds="[0,0][1080,2400]">
  <node index="0" text="Example Domain" resource-id=""
    class="android.widget.TextView" package="com.android.chrome"
    content-desc="" clickable="true" enabled="true" focusable="true"
    bounds="[100,300][980,400]"/>
</hierarchy>"""


class TestExtractJson:
    def test_valid(self) -> None:
        result = _extract_json('some text {"key": "value"} more')
        assert result == {"key": "value"}

    def test_no_json(self) -> None:
        result = _extract_json("no json here")
        assert result is None

    def test_nested(self) -> None:
        result = _extract_json('{"outer": {"inner": 1}}')
        assert result == {"outer": {"inner": 1}}


class TestPlanResult:
    def test_defaults(self) -> None:
        result = PlanResult(success=True, task="test")
        assert result.steps_completed == 0


class TestPlannerIntegration:
    @pytest.mark.asyncio
    async def test_simple_task_launch_and_done(
        self, planner: Planner, mock_llm: AsyncMock,
        env: MockEnvironment, executor: Executor,
    ) -> None:
        env.set_ui_dump(_home_xml())
        env.mock_command(
            "adb shell monkey -p com.android.chrome "
            "-c android.intent.category.LAUNCHER 1",
            ShellResult(stdout="", stderr="", returncode=0),
        )

        responses = [
            LLMResponse(
                content='{"action": "launch_app", "params": {"package": "com.android.chrome"}}',
                json={"action": "launch_app", "params": {"package": "com.android.chrome"}},
                model="gemini",
            ),
            LLMResponse(
                content='{"action": "done", "params": {"summary": "Chrome launched"}}',
                json={"action": "done", "params": {"summary": "Chrome launched"}},
                model="gemini",
            ),
        ]
        mock_llm.send_message = AsyncMock(side_effect=responses)

        result = await planner.run("Open Chrome")
        assert result.success is True
        assert result.final_state == "done"
        assert result.steps_completed == 2

    @pytest.mark.asyncio
    async def test_task_with_tap(
        self, planner: Planner, mock_llm: AsyncMock,
        env: MockEnvironment, executor: Executor,
    ) -> None:
        env.set_ui_dump(_home_xml())
        env.mock_command(
            "adb shell input tap 150 350",
            ShellResult(stdout="", stderr="", returncode=0),
        )

        responses = [
            LLMResponse(
                content='{"action": "tap", "params": {"x": 150, "y": 350}}',
                json={"action": "tap", "params": {"x": 150, "y": 350}},
                model="gemini",
            ),
            LLMResponse(
                content='{"action": "done", "params": {"summary": "Tapped Chrome"}}',
                json={"action": "done", "params": {"summary": "Tapped Chrome"}},
                model="gemini",
            ),
        ]
        mock_llm.send_message = AsyncMock(side_effect=responses)

        result = await planner.run("Tap Chrome icon")
        assert result.success is True
        assert result.steps_completed == 2

    @pytest.mark.asyncio
    async def test_llm_returns_non_json_then_recovers(
        self, planner: Planner, mock_llm: AsyncMock,
        env: MockEnvironment, executor: Executor,
    ) -> None:
        env.set_ui_dump(_home_xml())

        responses = [
            LLMResponse(content="I think we should tap...", json=None, model="gemini"),
            LLMResponse(
                content='{"action": "done", "params": {"summary": "ok"}}',
                json={"action": "done", "params": {"summary": "ok"}},
                model="gemini",
            ),
        ]
        mock_llm.send_message = AsyncMock(side_effect=responses)

        result = await planner.run("Test")
        assert result.success is True

    @pytest.mark.asyncio
    async def test_task_fails_with_fail_action(
        self, planner: Planner, mock_llm: AsyncMock,
        env: MockEnvironment, executor: Executor,
    ) -> None:
        env.set_ui_dump(_home_xml())

        responses = [
            LLMResponse(
                content='{"action": "fail", "params": {"reason": "Cannot do it"}}',
                json={"action": "fail", "params": {"reason": "Cannot do it"}},
                model="gemini",
            ),
        ]
        mock_llm.send_message = AsyncMock(side_effect=responses)

        result = await planner.run("Impossible task")
        assert result.success is False
        assert result.final_state == "fail"

    @pytest.mark.asyncio
    async def test_max_steps_timeout(
        self, planner: Planner, mock_llm: AsyncMock,
        env: MockEnvironment, executor: Executor,
    ) -> None:
        planner._config.max_steps_per_task = 3
        env.set_ui_dump(_home_xml())

        loop_response = LLMResponse(
            content='{"action": "wait", "params": {"ms": 10}}',
            json={"action": "wait", "params": {"ms": 10}},
            model="gemini",
        )
        mock_llm.send_message = AsyncMock(return_value=loop_response)

        result = await planner.run("Loop test")
        assert result.success is False
        assert result.final_state == "timeout"
        assert result.steps_completed == 3

    @pytest.mark.asyncio
    async def test_guard_blocks_red_action(
        self, planner: Planner, mock_llm: AsyncMock,
        env: MockEnvironment, executor: Executor,
    ) -> None:
        planner._guard = Guard(safety_mode="normal")
        planner._guard.request_user_confirmation = lambda action: False  # type: ignore[method-assign]
        env.set_ui_dump(_home_xml())
        env.mock_command(
            "reboot",
            ShellResult(stdout="rebooted", stderr="", returncode=0),
        )

        responses = [
            LLMResponse(
                content='{"action": "shell", "params": {"command": "reboot"}}',
                json={"action": "shell", "params": {"command": "reboot"}},
                model="gemini",
            ),
            LLMResponse(
                content='{"action": "done", "params": {"summary": "ok"}}',
                json={"action": "done", "params": {"summary": "ok"}},
                model="gemini",
            ),
        ]
        mock_llm.send_message = AsyncMock(side_effect=responses)

        result = await planner.run("Test with blocked action")
        assert result.success is False
        assert result.final_state == "denied"
        assert result.context is not None
        assert result.context.steps[0].result.success is False
        assert mock_llm.send_message.await_count == 1

    @pytest.mark.asyncio
    async def test_format_result(self, planner: Planner, mock_llm: AsyncMock) -> None:
        result = PlanResult(
            success=True, task="Open app",
            steps_completed=2, final_state="done",
            total_duration_ms=1500,
            context=Context(task="Open app"),
        )
        output = planner.format_result(result)
        assert "SUCCESS" in output
        assert "Open app" in output
        assert "Steps: 2" in output

