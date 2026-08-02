"""Native Android app environment (future)."""

from .environment import Environment, ShellResult


class NativeAppEnvironment(Environment):
    def run_shell(self, command: str, timeout: int = 30) -> ShellResult:
        raise NotImplementedError

    def read_file(self, path: str) -> str:
        raise NotImplementedError

    def write_file(self, path: str, content: str) -> None:
        raise NotImplementedError

    def file_exists(self, path: str) -> bool:
        raise NotImplementedError

    def exec_adb(self, command: str, timeout: int = 10) -> str:
        raise NotImplementedError

    def get_screenshot(self) -> bytes:
        raise NotImplementedError

    def get_ui_dump(self) -> str:
        raise NotImplementedError
