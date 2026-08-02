"""Termux environment — runs on Android device via Termux."""

from __future__ import annotations

import contextlib
import logging
import os
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

from .environment import Environment, ShellResult

logger = logging.getLogger(__name__)


class TermuxEnvironment(Environment):
    def __init__(self, use_adb: bool | None = None) -> None:
        if use_adb is None:
            use_adb = _detect_adb()
        self._use_adb = use_adb
        if self._use_adb:
            _ensure_adb_connected()
            logger.info("TermuxEnvironment: using ADB bridge")
        else:
            logger.info("TermuxEnvironment: direct shell (no ADB)")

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
            return ShellResult(
                stdout="",
                stderr=f"Command timed out after {timeout}s",
                returncode=1,
            )
        except Exception as e:
            return ShellResult(stdout="", stderr=str(e), returncode=1)

    def read_file(self, path: str) -> str:
        try:
            return Path(path).read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError) as e:
            logger.warning("Failed to read %s: %s", path, e)
            return ""

    def write_file(self, path: str, content: str) -> None:
        Path(path).write_text(content, encoding="utf-8")

    def file_exists(self, path: str) -> bool:
        return Path(path).exists()

    def exec_adb(self, command: str, timeout: int = 10) -> str:
        full_cmd = f"adb shell {command}" if self._use_adb else command

        result = self.run_shell(full_cmd, timeout=timeout)
        if result.returncode != 0:
            error_msg = result.stderr.strip() or "adb command failed"
            raise RuntimeError(error_msg)
        return result.stdout

    def get_screenshot(self) -> bytes:
        if self._use_adb:
            return self._screenshot_via_adb()
        else:
            return self._screenshot_direct()

    def _screenshot_via_adb(self) -> bytes:
        with tempfile.NamedTemporaryFile(suffix=".png", delete=False) as tmp:
            tmp_path = tmp.name
        try:
            self.run_shell(f"adb exec-out screencap -p > {tmp_path}", timeout=15)
            time.sleep(0.3)
            data = Path(tmp_path).read_bytes()
            if not data:
                raise RuntimeError("Screenshot is empty")
            return data
        finally:
            with contextlib.suppress(OSError):
                os.unlink(tmp_path)

    def _screenshot_direct(self) -> bytes:
        with tempfile.NamedTemporaryFile(suffix=".png", delete=False) as tmp:
            tmp_path = tmp.name
        try:
            self.run_shell(f"screencap -p {tmp_path}", timeout=10)
            time.sleep(0.2)
            data = Path(tmp_path).read_bytes()
            if not data:
                raise RuntimeError("Screenshot is empty")
            return data
        finally:
            with contextlib.suppress(OSError):
                os.unlink(tmp_path)

    def get_ui_dump(self) -> str:
        dump_path = "/sdcard/lldroid_ui_dump.xml"

        try:
            if self._use_adb:
                self.run_shell(
                    f"adb shell uiautomator dump {dump_path} && adb shell cat {dump_path}",
                    timeout=15,
                )
            else:
                self.run_shell(f"uiautomator dump {dump_path}", timeout=15)

            time.sleep(0.3)

            data = ""
            if self._use_adb:
                result = self.run_shell(f"adb shell cat {dump_path}", timeout=5)
                if result.returncode == 0:
                    data = result.stdout

            if not data:
                data = self.read_file(dump_path)

            if not data.strip():
                raise RuntimeError("UI dump is empty")

            if data.startswith("UI hierchary dumped to:"):
                data = data.split("\n", 1)[-1] if "\n" in data else ""

            return data
        finally:
            if self._use_adb:
                self.run_shell(f"adb shell rm -f {dump_path}", timeout=5)
            else:
                with contextlib.suppress(OSError):
                    os.remove(dump_path)


def _detect_adb() -> bool:
    if shutil.which("adb"):
        try:
            result = subprocess.run(
                "adb devices", shell=True, capture_output=True, text=True, timeout=5,
            )
            lines = result.stdout.strip().split("\n")
            return any(
                "\tdevice" in line or ":5555" in line
                for line in lines[1:] if line.strip()
            )
        except Exception:
            pass
    return False


def _ensure_adb_connected() -> None:
    try:
        result = subprocess.run(
            "adb devices", shell=True, capture_output=True, text=True, timeout=5,
        )
        if "device" not in result.stdout:
            logger.info("No ADB device connected, trying localhost...")
            subprocess.run(
                "adb connect localhost:5555",
                shell=True, capture_output=True, text=True, timeout=10,
            )
    except Exception:
        logger.warning("ADB not available — device control may not work")
