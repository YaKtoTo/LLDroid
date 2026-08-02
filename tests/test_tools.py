"""Tests for tools registry module."""

import pytest

from src.env_mock import MockEnvironment
from src.environment import ShellResult
from src.executor import Executor
from src.tools import TOOLS_SCHEMA, ToolsRegistry


@pytest.fixture
def env() -> MockEnvironment:
    return MockEnvironment()


@pytest.fixture
def executor(env: MockEnvironment) -> Executor:
    return Executor(env)


@pytest.fixture
def registry(executor: Executor) -> ToolsRegistry:
    return ToolsRegistry(executor)


class TestToolsSchema:
    def test_all_tools_present(self) -> None:
        names = {t["function"]["name"] for t in TOOLS_SCHEMA}  # type: ignore[index]
        expected = {
            "tap", "swipe", "long_press", "input_text", "press_key",
            "launch_app", "wait", "screenshot", "shell", "done", "fail",
        }
        assert names == expected

    def test_each_has_required_properties(self) -> None:
        for tool in TOOLS_SCHEMA:
            func = tool["function"]  # type: ignore[index]
            assert "name" in func
            assert "description" in func
            assert "parameters" in func


class TestToolsRegistryExecute:
    @pytest.mark.asyncio
    async def test_execute_tap(self, registry: ToolsRegistry, env: MockEnvironment) -> None:
        env.mock_command(
            "adb shell input tap 100 200",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = await registry.execute_tool("tap", {"x": 100, "y": 200})
        assert result["success"] is True

    @pytest.mark.asyncio
    async def test_execute_unknown_tool(self, registry: ToolsRegistry) -> None:
        result = await registry.execute_tool("unknown", {})
        assert "error" in result
        assert "Unknown tool" in result["error"]

    @pytest.mark.asyncio
    async def test_get_schema(self, registry: ToolsRegistry) -> None:
        schema = registry.get_tools_schema()
        assert len(schema) == len(TOOLS_SCHEMA)
