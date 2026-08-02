"""Tests for executor module."""

import pytest

from src.env_mock import MockEnvironment
from src.environment import ShellResult
from src.executor import Action, Executor, _escape_text


@pytest.fixture
def env() -> MockEnvironment:
    return MockEnvironment()


@pytest.fixture
def executor(env: MockEnvironment) -> Executor:
    return Executor(env)


class TestEscapeText:
    def test_plain(self) -> None:
        assert _escape_text("hello") == "hello"

    def test_spaces(self) -> None:
        assert _escape_text("hello world") == "hello%sworld"

    def test_special_chars(self) -> None:
        escaped = _escape_text('a"b&c')
        assert '\\"' in escaped
        assert "\\&" in escaped

    def test_newline(self) -> None:
        assert _escape_text("line1\nline2") == "line1 line2"


class TestAction:
    def test_create(self) -> None:
        action = Action(action="tap", params={"x": 100, "y": 200})
        assert action.action == "tap"
        assert action.params["x"] == 100

    def test_validation_fails_invalid_action(self) -> None:
        with pytest.raises(ValueError):
            Action(action="invalid_action")


class TestExecutorTap:
    @pytest.mark.asyncio
    async def test_tap_success(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input tap 100 200",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.tap(x=100, y=200)
        assert result.success is True
        assert result.action.action == "tap"

    @pytest.mark.asyncio
    async def test_tap_failure(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input tap 100 200",
            ShellResult(stdout="", stderr="device offline", returncode=1),
        )
        result = await executor.tap(x=100, y=200)
        assert result.success is False
        assert result.error is not None


class TestExecutorSwipe:
    @pytest.mark.asyncio
    async def test_swipe_success(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input swipe 100 200 300 400 500",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.swipe(100, 200, 300, 400, duration_ms=500)
        assert result.success is True

    @pytest.mark.asyncio
    async def test_swipe_default_duration(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input swipe 0 0 100 100 300",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.swipe(0, 0, 100, 100)
        assert result.success is True


class TestExecutorLongPress:
    @pytest.mark.asyncio
    async def test_long_press(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input swipe 50 50 50 50 1000",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.long_press(50, 50, duration_ms=1000)
        assert result.success is True


class TestExecutorInputText:
    @pytest.mark.asyncio
    async def test_input_text(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            'adb shell input text "hello"',
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.input_text("hello")
        assert result.success is True

    @pytest.mark.asyncio
    async def test_input_text_with_spaces(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            'adb shell input text "hello%sworld"',
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.input_text("hello world")
        assert result.success is True


class TestExecutorPressKey:
    @pytest.mark.asyncio
    async def test_press_key_back(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input keyevent 4",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.press_key("BACK")
        assert result.success is True

    @pytest.mark.asyncio
    async def test_press_key_home(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input keyevent 3",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.press_key("HOME")
        assert result.success is True

    @pytest.mark.asyncio
    async def test_press_key_unknown(self, executor: Executor) -> None:
        result = await executor.press_key("INVALID_KEY")
        assert result.success is False
        assert "Unknown key" in (result.error or "")


class TestExecutorLaunchApp:
    @pytest.mark.asyncio
    async def test_launch_app(self, executor: Executor, env: MockEnvironment) -> None:
        cmd = "monkey -p com.example.app -c android.intent.category.LAUNCHER 1"
        env.mock_command(
            f"adb shell {cmd}",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.launch_app("com.example.app")
        assert result.success is True

    @pytest.mark.asyncio
    async def test_launch_app_with_activity(self, executor: Executor, env: MockEnvironment) -> None:
        cmd = "am start -n com.example.app/.MainActivity"
        env.mock_command(
            f"adb shell {cmd}",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await executor.launch_app("com.example.app", ".MainActivity")
        assert result.success is True


class TestExecutorWait:
    @pytest.mark.asyncio
    async def test_wait(self, executor: Executor) -> None:
        result = await executor.wait(ms=50)
        assert result.success is True
        assert result.duration_ms >= 50


class TestExecutorShell:
    @pytest.mark.asyncio
    async def test_shell_success(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "ls",
            ShellResult(stdout="file.txt", stderr="", returncode=0),
        )
        result = await executor.shell("ls")
        assert result.success is True
        assert result.output == "file.txt"

    @pytest.mark.asyncio
    async def test_shell_failure(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "bad_cmd",
            ShellResult(stdout="", stderr="not found", returncode=1),
        )
        result = await executor.shell("bad_cmd")
        assert result.success is False
        assert result.error == "not found"


class TestExecutorExecute:
    @pytest.mark.asyncio
    async def test_execute_routes_tap(self, executor: Executor, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input tap 10 20",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        action = Action(action="tap", params={"x": 10, "y": 20})
        result = await executor.execute(action)
        assert result.success is True

    @pytest.mark.asyncio
    async def test_execute_unknown_action(self, executor: Executor) -> None:
        action = Action(action="done")
        result = await executor.execute(action)
        assert result.success is True
        assert result.action.action == "done"

    @pytest.mark.asyncio
    async def test_execute_invalid_type(self, executor: Executor) -> None:
        action = Action(action="tap", params={"x": "abc", "y": "def"})
        result = await executor.execute(action)
        assert result.success is False


class TestExecutorDone:
    @pytest.mark.asyncio
    async def test_done(self, executor: Executor) -> None:
        result = await executor.done(summary="Task completed")
        assert result.success is True
        assert result.output == "Task completed"


class TestExecutorFail:
    @pytest.mark.asyncio
    async def test_fail(self, executor: Executor) -> None:
        result = await executor.fail(reason="Could not complete")
        assert result.success is False
        assert result.error == "Could not complete"
