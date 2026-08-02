# ruff: noqa: F821
"""Abstract environment interface for platform abstraction."""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .config import Config


@dataclass
class ShellResult:
    stdout: str
    stderr: str
    returncode: int


class Environment(ABC):
    @abstractmethod
    def run_shell(self, command: str, timeout: int = 30) -> ShellResult: ...

    @abstractmethod
    def read_file(self, path: str) -> str: ...

    @abstractmethod
    def write_file(self, path: str, content: str) -> None: ...

    @abstractmethod
    def file_exists(self, path: str) -> bool: ...

    @abstractmethod
    def exec_adb(self, command: str, timeout: int = 10) -> str: ...

    @abstractmethod
    def get_screenshot(self) -> bytes: ...

    @abstractmethod
    def get_ui_dump(self) -> str: ...

    def send_sms(self, number: str, text: str) -> None:
        raise NotImplementedError

    def get_location(self) -> tuple[float, float]:
        raise NotImplementedError

    def make_call(self, number: str) -> None:
        raise NotImplementedError


def create_environment(config: Config) -> Environment:
    env_type = config.environment

    if env_type == "auto":
        import os
        env_type = "termux" if os.environ.get("TERMUX_VERSION") else "mock"

    if env_type == "mock":
        from .env_mock import MockEnvironment
        return MockEnvironment()
    elif env_type == "termux":
        from .env_termux import TermuxEnvironment
        return TermuxEnvironment()
    elif env_type == "native":
        from .env_native import NativeAppEnvironment
        return NativeAppEnvironment()
    else:
        raise ValueError(f"Unknown environment type: {env_type}")
