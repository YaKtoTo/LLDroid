"""PC ADB environment - controls Android device via ADB from PC."""

from __future__ import annotations

import contextlib
import logging
import os
import shlex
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
        _verify_connection(self._adb, device)

    def _run_adb(self, *args: str, timeout: int = 15) -> subprocess.CompletedProcess[str]:
        cmd = self._adb + list(args)
        return subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )

    def run_shell(self, command: str, timeout: int = 30) -> ShellResult:
        try:
            proc = self._run_adb("shell", command, timeout=timeout)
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
            proc = self._run_adb("shell", "cat", shlex.quote(path), timeout=5)
        except Exception as e:
            raise RuntimeError(f"Failed to read {path}: {e}") from e
        if proc.returncode != 0:
            raise RuntimeError(
                proc.stderr.strip() or f"Failed to read {path} (code {proc.returncode})",
            )
        return proc.stdout

    def write_file(self, path: str, content: str) -> None:
        with tempfile.NamedTemporaryFile(
            mode="w", suffix=".tmp", delete=False, encoding="utf-8",
        ) as tmp:
            tmp.write(content)
            tmp_path = tmp.name
        try:
            proc = self._run_adb("push", tmp_path, path, timeout=10)
            if proc.returncode != 0:
                raise RuntimeError(
                    proc.stderr.strip()
                    or proc.stdout.strip()
                    or f"adb push failed (code {proc.returncode})",
                )
        finally:
            with contextlib.suppress(OSError):
                os.unlink(tmp_path)

    def file_exists(self, path: str) -> bool:
        quoted = shlex.quote(path)
        proc = self._run_adb(
            "shell", f"test -f {quoted} && echo yes || echo no", timeout=5,
        )
        return "yes" in proc.stdout

    def exec_adb(self, command: str, timeout: int = 10) -> str:
        proc = self._run_adb("shell", command, timeout=timeout)
        if proc.returncode != 0:
            raise RuntimeError(
                proc.stderr.strip() or proc.stdout.strip()
                or f"ADB command failed: {command}",
            )
        return proc.stdout + (proc.stderr if proc.stderr else "")

    def get_screenshot(self) -> bytes:
        proc = subprocess.run(
            self._adb + ["exec-out", "screencap", "-p"],
            capture_output=True,
            timeout=15,
        )
        if proc.returncode != 0:
            stderr = proc.stderr.decode("utf-8", errors="replace")
            raise RuntimeError(f"Screenshot failed: {stderr}")
        if not proc.stdout:
            raise RuntimeError("Screenshot is empty")
        return proc.stdout

    def get_ui_dump(self) -> str:
        tmp = "/sdcard/lldroid_ui.xml"
        self._run_adb("shell", "rm", "-f", tmp, timeout=5)
        result = self._run_adb("shell", "uiautomator", "dump", tmp, timeout=30)
        if result.returncode != 0:
            raise RuntimeError(
                f"UI dump failed: code={result.returncode}, "
                f"output={(result.stderr or result.stdout).strip()[:120]}",
            )
        time.sleep(1.0)
        cat = self._run_adb("shell", "cat", tmp, timeout=5)
        self._run_adb("shell", "rm", "-f", tmp, timeout=5)
        if cat.returncode != 0 or not cat.stdout.strip():
            raise RuntimeError(
                f"UI dump failed: code={result.returncode}, "
                f"cat_output={cat.stdout[:80] if cat.stdout else 'empty'}",
            )
        return cat.stdout


def _parse_adb_devices(stdout: str, device: str | None) -> list[str]:
    lines = stdout.strip().splitlines()
    found: list[str] = []
    for line in lines[1:]:
        stripped = line.strip()
        if not stripped or "\tdevice" not in line:
            continue
        serial = stripped.split()[0]
        if device is None or serial == device:
            found.append(serial)
    return found


def _verify_connection(adb: list[str], device: str | None = None) -> None:
    try:
        result = subprocess.run(
            adb + ["devices"],
            capture_output=True,
            text=True,
            timeout=5,
        )
        devices = _parse_adb_devices(result.stdout, device)
        if not devices:
            if device is None:
                logger.warning("No devices found via ADB. Trying localhost:5555...")
                subprocess.run(
                    adb + ["connect", "localhost:5555"],
                    capture_output=True,
                    timeout=10,
                )
                result = subprocess.run(
                    adb + ["devices"],
                    capture_output=True,
                    text=True,
                    timeout=5,
                )
                devices = _parse_adb_devices(result.stdout, None)
                if devices:
                    logger.info("ADB devices: %d connected", len(devices))
                    return
            raise RuntimeError(
                f"ADB device not found: {device}"
                if device
                else "No devices found via ADB",
            )
        logger.info("ADB devices: %d connected", len(devices))
    except FileNotFoundError as e:
        raise RuntimeError("ADB not found. Install Android SDK Platform Tools.") from e
    except RuntimeError:
        raise
    except Exception as e:
        raise RuntimeError(f"ADB error: {e}") from e
