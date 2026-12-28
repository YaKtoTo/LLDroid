"""Mock environment for development and testing on PC."""

from .environment import Environment, ShellResult


class MockEnvironment(Environment):
    def __init__(self) -> None:
        self._commands: dict[str, ShellResult] = {}
        self._screenshot: bytes = b""
        self._ui_dump: str = ""
        self._files: dict[str, str] = {}

    def mock_command(self, cmd: str, result: ShellResult) -> None:
        self._commands[cmd] = result

    def set_screenshot(self, data: bytes) -> None:
        self._screenshot = data

    def set_ui_dump(self, xml: str) -> None:
        self._ui_dump = xml

    def run_shell(self, command: str, timeout: int = 30) -> ShellResult:
        return self._commands.get(
            command, ShellResult(stdout="", stderr="command not mocked", returncode=1)
        )

    def read_file(self, path: str) -> str:
        return self._files.get(path, "")

    def write_file(self, path: str, content: str) -> None:
        self._files[path] = content

    def file_exists(self, path: str) -> bool:
        return path in self._files

    def exec_adb(self, command: str, timeout: int = 10) -> str:
        result = self.run_shell(f"adb shell {command}", timeout)
        if result.returncode != 0:
            raise RuntimeError(
                result.stderr.strip() or result.stdout.strip() or "adb shell failed",
            )
        return result.stdout + (result.stderr if result.stderr else "")

    def get_screenshot(self) -> bytes:
        return self._screenshot

    def get_ui_dump(self) -> str:
        return self._ui_dump
