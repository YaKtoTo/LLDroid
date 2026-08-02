"""PC ADB environment — controls Android device via ADB from PC."""

from __future__ import annotations

import contextlib
import logging
import os
import subprocess
import tempfile
import time

from .environment import Environment, ShellResult

logger = logging.getLogger(__name__)


class PCADBEnvironment(Environment):
    def __init__(self, device: str | None = None) -> None:
        self._device = device
        self._adb = ["adb"]
        if device:
            self._adb += ["-s", device]
        _verify_connection(self._adb)

    def _run_adb(self, *args: str, timeout: int = 15) -> subprocess.CompletedProcess[str]:
        cmd = self._adb + list(args)
        return subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=timeout,
        )

    def run_shell(self, command: str, timeout: int = 30) -> ShellResult:
        try:
            proc = subprocess.run(
                command,
                shell=True,
                capture_output=True,
                text=True,
                timeout=timeout,
            )
            return ShellResult(
                stdout=proc.stdout,
                stderr=proc.stderr,
                returncode=proc.returncode,
            )
        except subprocess.TimeoutExpired:
            return ShellResult(stdout="", stderr=f"Timeout: {timeout}s", returncode=1)
        except Exception as e:
            return ShellResult(stdout="", stderr=str(e), returncode=1)

    def read_file(self, path: str) -> str:
        try:
            proc = self._run_adb("shell", "cat", path, timeout=5)
            if proc.returncode == 0:
                return proc.stdout
        except Exception as e:
            logger.warning("Failed to read %s: %s", path, e)
        return ""

    def write_file(self, path: str, content: str) -> None:
        with tempfile.NamedTemporaryFile(
            mode="w", suffix=".tmp", delete=False, encoding="utf-8",
        ) as tmp:
            tmp.write(content)
            tmp_path = tmp.name
        try:
            subprocess.run(
                self._adb + ["push", tmp_path, path],
                capture_output=True,
                timeout=10,
            )
        finally:
            with contextlib.suppress(OSError):
                os.unlink(tmp_path)

    def file_exists(self, path: str) -> bool:
        proc = self._run_adb("shell", f"test -f {path} && echo yes || echo no", timeout=5)
        return "yes" in proc.stdout

    def exec_adb(self, command: str, timeout: int = 10) -> str:
        proc = self._run_adb("shell", command, timeout=timeout)
        if proc.returncode != 0:
            raise RuntimeError(proc.stderr.strip() or f"ADB command failed: {command}")
        return proc.stdout

    def get_screenshot(self) -> bytes:
        proc = subprocess.run(
            self._adb + ["exec-out", "screencap", "-p"],
            capture_output=True,
            timeout=15,
        )
        if proc.returncode != 0:
            raise RuntimeError(f"Screenshot failed: {proc.stderr.decode()}")
        if not proc.stdout:
            raise RuntimeError("Screenshot is empty")
        return proc.stdout

    def get_ui_dump(self) -> str:
        proc = subprocess.run(
            self._adb + ["exec-out", "uiautomator", "dump", "/dev/tty"],
            capture_output=True,
            timeout=15,
        )
        out = ""
        if proc.stdout:
            out = proc.stdout.decode("utf-8", errors="replace")
        if not out or "UI hierchary" in out:
            tmp = "/sdcard/lldroid_ui.xml"
            self._run_adb("shell", "uiautomator", "dump", tmp, timeout=15)
            time.sleep(0.5)
            cat = self._run_adb("shell", "cat", tmp, timeout=5)
            if cat.returncode == 0 and cat.stdout.strip():
                out = cat.stdout
            self._run_adb("shell", "rm", "-f", tmp, timeout=5)
        if not out.strip():
            raise RuntimeError("UI dump is empty")
        return out


def _verify_connection(adb: list[str]) -> None:
    try:
        result = subprocess.run(
            adb + ["devices"],
            capture_output=True,
            text=True,
            timeout=5,
        )
        lines = result.stdout.strip().split("\n")
        devices = [
            line for line in lines[1:]
            if line.strip() and "\tdevice" in line
        ]
        if not devices:
            logger.warning("No devices found via ADB. Trying localhost:5555...")
            subprocess.run(
                adb + ["connect", "localhost:5555"],
                capture_output=True,
                timeout=10,
            )
        else:
            logger.info("ADB devices: %d connected", len(devices))
    except FileNotFoundError as e:
        raise RuntimeError("ADB not found. Install Android SDK Platform Tools.") from e
    except Exception as e:
        raise RuntimeError(f"ADB error: {e}") from e
