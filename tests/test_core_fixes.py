"""Regression tests for audit bug fixes in Python core."""

from __future__ import annotations

import asyncio
from pathlib import Path
from unittest.mock import AsyncMock

import pytest

from src.audit import MAX_BUFFERED_ENTRIES, AuditLogger
from src.checkpoint import CheckpointManager
from src.config import Config
from src.context import Context
from src.env_mock import MockEnvironment
from src.environment import ShellResult
from src.executor import Action, ActionResult, Executor
from src.guard import DangerLevel, Guard
from src.ui_parser import UIParser
from src.watchdog import Watchdog, with_watchdog


class TestGuardFixes:
    def test_forbidden_overrides_custom_rule(self) -> None:
        guard = Guard()
        guard.add_custom_rule(".*", DangerLevel.GREEN)
        result = guard.check(Action(action="shell", params={"command": "rm -rf /"}))
        assert result.level == DangerLevel.RED

    def test_invalid_custom_regex_does_not_break_check(self) -> None:
        guard = Guard()
        with pytest.raises(ValueError):
            guard.add_custom_rule("[", DangerLevel.GREEN)
        assert guard.check(Action(action="shell", params={"command": "ls"})).allowed

    def test_load_rules_skips_invalid_regex(self, tmp_path: Path) -> None:
        rules = tmp_path / "rules.json"
        rules.write_text('[{"pattern": "[", "level": "green"}]', encoding="utf-8")
        guard = Guard()
        guard.load_rules_file(str(rules))
        result = guard.check(Action(action="shell", params={"command": "reboot"}))
        assert result.level == DangerLevel.RED

    @pytest.mark.parametrize(
        "command",
        [
            "ls /; reboot",
            "ls / | sh",
            "ls / && rm -rf /",
            "find /sdcard -delete",
            "ls $(reboot)",
            "ls > /etc/passwd",
        ],
    )
    def test_readonly_chain_metachars_and_flags_are_not_yellow(self, command: str) -> None:
        guard = Guard()
        result = guard.check(Action(action="shell", params={"command": command}))
        assert result.level == DangerLevel.RED


class TestExecutorValidation:
    @pytest.mark.asyncio
    async def test_tap_rejects_string_injection(self) -> None:
        env = MockEnvironment()
        executor = Executor(env)
        result = await executor.tap(x="1; reboot", y=2)  # type: ignore[arg-type]
        assert result.success is False

    @pytest.mark.asyncio
    async def test_launch_rejects_bad_package(self) -> None:
        env = MockEnvironment()
        executor = Executor(env)
        result = await executor.launch_app("com.app; reboot")
        assert result.success is False

    @pytest.mark.asyncio
    async def test_launch_detects_android_error_output(self, ) -> None:
        env = MockEnvironment()
        env.mock_command(
            "adb shell monkey -p com.example.app -c android.intent.category.LAUNCHER 1",
            ShellResult(
                stdout="** No activities found to run, monkey aborted.",
                stderr="",
                returncode=0,
            ),
        )
        executor = Executor(env)
        result = await executor.launch_app("com.example.app")
        assert result.success is False

    @pytest.mark.asyncio
    async def test_execute_passes_timeout_to_handler(self) -> None:
        env = MockEnvironment()
        executor = Executor(env)
        seen: dict[str, object] = {}

        async def fake_shell(command: str, timeout: int = 30) -> ActionResult:
            seen["timeout"] = timeout
            return ActionResult(
                success=True,
                action=Action(action="shell", params={"command": command}),
            )

        executor.shell = fake_shell  # type: ignore[method-assign]
        result = await executor.execute(
            Action(action="shell", params={"command": "ls"}), timeout=7,
        )
        assert result.success is True
        assert seen["timeout"] == 7


class TestToolsRegistryFixes:
    @pytest.mark.asyncio
    async def test_private_attribute_not_callable(self) -> None:
        from src.tools import ToolsRegistry

        registry = ToolsRegistry(Executor(MockEnvironment()))
        result = await registry.execute_tool("_env", {})
        assert "error" in result
        assert "success" not in result


class TestCoreFixes:
    def test_negative_bounds_parsed(self) -> None:
        xml = """<hierarchy bounds="[0,0][1080,2400]">
          <node text="edge" class="android.widget.TextView" bounds="[-50,10][200,100]"/>
        </hierarchy>"""
        screen = UIParser().parse_dump(xml)
        el = screen.elements[0]
        assert el.bounds == (-50, 10, 200, 100)
        assert el.center == (75, 55)

    def test_checkpoint_traversal_and_cleanup_zero(self, tmp_path: Path) -> None:
        manager = CheckpointManager(str(tmp_path))
        with pytest.raises(ValueError):
            manager.save(Context(task="t"), task_id="../../x")
        manager.save(Context(task="t"), task_id="one")
        manager.save(Context(task="t"), task_id="two")
        assert len(manager.list_checkpoints()) == 2
        manager.cleanup(max_keep=0)
        assert manager.list_checkpoints() == []

    def test_context_uses_configured_step_limit(self) -> None:
        ctx = Context(task="t", max_steps=12)
        messages = ctx.to_llm_messages(UIParser())
        assert "Step 1/12" in str(messages[1]["content"])

    def test_audit_buffer_is_bounded_on_write_failure(self, tmp_path: Path) -> None:
        logger = AuditLogger(str(tmp_path / "dir" / "audit.log"))
        for i in range(MAX_BUFFERED_ENTRIES + 50):
            logger.log_event("e", i=i)
        logger.flush()
        assert len(logger._entries) <= MAX_BUFFERED_ENTRIES  # noqa: SLF001

    @pytest.mark.asyncio
    async def test_watchdog_times_out_real_task(self) -> None:
        watchdog = Watchdog(timeout_seconds=0.05)

        @with_watchdog(watchdog)
        async def stuck() -> None:
            await asyncio.sleep(5)

        with pytest.raises(TimeoutError):
            await stuck()


class TestConfigFixes:
    def test_normalizes_and_rejects_bad_int(
        self, monkeypatch: pytest.MonkeyPatch, tmp_path: Path,
    ) -> None:
        monkeypatch.setenv("LLM_MODEL", " DeepSeek ")
        monkeypatch.setenv("SAFETY_MODE", "PERMISSIVE")
        monkeypatch.setenv("ENVIRONMENT", "PCADB")
        monkeypatch.setenv("MAX_STEPS_PER_TASK", "")
        monkeypatch.setenv("STEP_TIMEOUT_SECONDS", "10")
        cfg = Config.from_env(str(tmp_path / "missing.env"))
        assert cfg.llm_model == "deepseek"
        assert cfg.safety_mode == "permissive"
        assert cfg.environment == "pcadb"
        assert cfg.max_steps_per_task == 30

        monkeypatch.setenv("MAX_STEPS_PER_TASK", "30s")
        with pytest.raises(ValueError, match="MAX_STEPS_PER_TASK"):
            Config.from_env(str(tmp_path / "missing.env"))

    def test_parse_json_safe_rejects_non_dict(self) -> None:
        from src.llm_client import parse_json_safe

        assert parse_json_safe("[1,2]") is None
        assert parse_json_safe("123") is None
        assert parse_json_safe('{"a": 1}') == {"a": 1}

    @pytest.mark.asyncio
    async def test_retry_does_not_retry_4xx(self) -> None:
        from src.llm_client import with_retry

        calls = 0

        class BadRequestError(Exception):
            status_code = 400

        @with_retry(max_retries=3, base_delay=0.01)
        async def func() -> str:
            nonlocal calls
            calls += 1
            raise BadRequestError("bad request")

        with pytest.raises(BadRequestError):
            await func()
        assert calls == 1

    @pytest.mark.asyncio
    async def test_retry_retries_503(self) -> None:
        from src.llm_client import with_retry

        calls = 0

        class ServerError(Exception):
            status_code = 503

        @with_retry(max_retries=3, base_delay=0.01)
        async def func() -> str:
            nonlocal calls
            calls += 1
            if calls < 3:
                raise ServerError("unavailable")
            return "ok"

        assert await func() == "ok"
        assert calls == 3


class TestPlannerVisionFixes:
    @pytest.mark.asyncio
    async def test_screenshot_is_used_for_vision_and_cleared(self) -> None:
        from src.config import Config
        from src.guard import Guard
        from src.llm_client import LLMResponse
        from src.planner import Planner

        config = Config(gemini_api_key="k", llm_model="gemini", max_steps_per_task=5)
        env = MockEnvironment()
        env.set_ui_dump('<hierarchy bounds="[0,0][100,100]"></hierarchy>')
        env.set_screenshot(b"\x89PNG\r\n\x1a\nnot-a-real-png")
        llm = AsyncMock()
        pl = Planner(config, env, llm, Executor(env), UIParser(), Guard())
        captured: list[list[dict[str, object]]] = []

        async def send(messages: list[dict[str, object]], model: str | None = None) -> LLMResponse:
            captured.append(messages)
            if len(captured) == 1:
                return LLMResponse(
                    content='{"action": "screenshot", "params": {}}',
                    json={"action": "screenshot", "params": {}},
                )
            return LLMResponse(
                content='{"action": "done", "params": {"summary": "ok"}}',
                json={"action": "done", "params": {"summary": "ok"}},
            )

        llm.send_message = AsyncMock(side_effect=send)
        # Invalid screenshot bytes make vision annotation fail gracefully and
        # fall back to text; the screenshot still gets cleared after decide.
        result = await pl.run("t")
        assert result.success is True
        assert result.context is not None
        assert result.context.current_screenshot is None

    @pytest.mark.asyncio
    async def test_valid_vision_screenshot_is_sent_and_cleared(self) -> None:
        from io import BytesIO

        from PIL import Image

        from src.config import Config
        from src.guard import Guard
        from src.llm_client import LLMResponse
        from src.planner import Planner

        buf = BytesIO()
        Image.new("RGB", (10, 10), "red").save(buf, format="PNG")
        png = buf.getvalue()
        config = Config(gemini_api_key="k", llm_model="gemini", max_steps_per_task=5)
        env = MockEnvironment()
        env.set_ui_dump('<hierarchy bounds="[0,0][10,10]"></hierarchy>')
        env.set_screenshot(png)
        llm = AsyncMock()
        pl = Planner(config, env, llm, Executor(env), UIParser(), Guard())
        captured: list[list[dict[str, object]]] = []

        async def send(messages: list[dict[str, object]], model: str | None = None) -> LLMResponse:
            captured.append(messages)
            if len(captured) == 1:
                return LLMResponse(
                    content='{"action": "screenshot", "params": {}}',
                    json={"action": "screenshot", "params": {}},
                )
            return LLMResponse(
                content='{"action": "done", "params": {"summary": "ok"}}',
                json={"action": "done", "params": {"summary": "ok"}},
            )

        llm.send_message = AsyncMock(side_effect=send)
        result = await pl.run("t")
        assert result.success is True
        second_user = captured[1][-1]["content"]
        assert isinstance(second_user, list)
        assert any(
            isinstance(item, dict) and item.get("type") == "image_url"
            for item in second_user
        )
        assert result.context is not None
        assert result.context.current_screenshot is None

def test_guard_single_ampersand_and_write_flags() -> None:
    from src.executor import Action
    from src.guard import DangerLevel, Guard

    g = Guard(safety_mode="strict")

    def check(command: str) -> DangerLevel:
        action = Action(action="shell", params={"command": command})
        return g.check(action).level

    assert check("ls / & sh /tmp/evil.sh") == DangerLevel.RED
    assert check("logcat -d -f /sdcard/x") == DangerLevel.RED
    assert check("find / -fprint /sdcard/x") == DangerLevel.RED
    assert check("rm -r -f /") == DangerLevel.RED
    assert check("rm${IFS}-rf${IFS}/") == DangerLevel.RED


def test_guard_forbidden_cannot_be_lowered_by_custom_rule() -> None:
    from src.executor import Action
    from src.guard import DangerLevel, Guard

    g = Guard(safety_mode="strict")
    g.add_custom_rule(".*", DangerLevel.GREEN)
    for command in ("rm -rf /", "rm -r -f /"):
        action = Action(action="shell", params={"command": command})
        assert g.check(action).level == DangerLevel.RED
