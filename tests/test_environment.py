"""Tests for environment module."""

import os
from unittest.mock import patch

import pytest

from src.config import Config
from src.env_mock import MockEnvironment
from src.environment import ShellResult, create_environment


class TestShellResult:
    def test_create(self) -> None:
        result = ShellResult(stdout="ok", stderr="", returncode=0)
        assert result.stdout == "ok"
        assert result.stderr == ""
        assert result.returncode == 0


class TestMockEnvironment:
    def test_run_shell_mocked(self) -> None:
        env = MockEnvironment()
        env.mock_command("ls", ShellResult(stdout="file1.txt", stderr="", returncode=0))
        result = env.run_shell("ls")
        assert result.stdout == "file1.txt"
        assert result.returncode == 0

    def test_run_shell_unmocked(self) -> None:
        env = MockEnvironment()
        result = env.run_shell("unknown_cmd")
        assert result.returncode == 1
        assert "not mocked" in result.stderr

    def test_exec_adb_success(self) -> None:
        env = MockEnvironment()
        env.mock_command(
            "adb shell input tap 100 200",
            ShellResult(stdout="", stderr="", returncode=0),
        )
        result = env.exec_adb("input tap 100 200")
        assert result == ""

    def test_exec_adb_failure(self) -> None:
        env = MockEnvironment()
        env.mock_command(
            "adb shell bad_command",
            ShellResult(stdout="", stderr="permission denied", returncode=1),
        )
        with pytest.raises(RuntimeError, match="permission denied"):
            env.exec_adb("bad_command")

    def test_file_operations(self) -> None:
        env = MockEnvironment()
        env.write_file("/test.txt", "hello")
        assert env.file_exists("/test.txt") is True
        assert env.file_exists("/nonexistent") is False
        assert env.read_file("/test.txt") == "hello"
        assert env.read_file("/nonexistent") == ""

    def test_screenshot(self) -> None:
        env = MockEnvironment()
        data = b"\x89PNG fake"
        env.set_screenshot(data)
        assert env.get_screenshot() == data

    def test_ui_dump(self) -> None:
        env = MockEnvironment()
        xml = '<hierarchy><node text="Hello"/></hierarchy>'
        env.set_ui_dump(xml)
        assert env.get_ui_dump() == xml

    def test_send_sms_not_implemented(self) -> None:
        env = MockEnvironment()
        with pytest.raises(NotImplementedError):
            env.send_sms("8800", "test")

    def test_get_location_not_implemented(self) -> None:
        env = MockEnvironment()
        with pytest.raises(NotImplementedError):
            env.get_location()

    def test_make_call_not_implemented(self) -> None:
        env = MockEnvironment()
        with pytest.raises(NotImplementedError):
            env.make_call("103")


class TestCreateEnvironment:
    def test_mock_environment(self) -> None:
        config = Config(
            gemini_api_key="test_key",
            environment="mock",
        )
        env = create_environment(config)
        assert isinstance(env, MockEnvironment)

    @patch.dict(os.environ, {}, clear=True)
    def test_auto_defaults_to_mock(self) -> None:
        config = Config(
            gemini_api_key="test_key",
            environment="auto",
        )
        env = create_environment(config)
        assert isinstance(env, MockEnvironment)

    @patch.dict(os.environ, {"TERMUX_VERSION": "0.118.0"})
    def test_auto_detects_termux(self) -> None:
        config = Config(
            gemini_api_key="test_key",
            environment="auto",
        )
        env = create_environment(config)
        assert type(env).__name__ == "TermuxEnvironment"

    def test_unknown_environment_raises(self) -> None:
        config = Config(
            gemini_api_key="test_key",
            environment="invalid",
        )
        with pytest.raises(ValueError, match="Unknown environment"):
            create_environment(config)
