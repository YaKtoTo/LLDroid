#!/usr/bin/env python3
"""Fail if tracked files contain token/API-key shaped secrets or keystores.

This is a lightweight guard, not a replacement for a full secret scanner.
It intentionally never prints the matched value.
"""
from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOKEN_RE = re.compile(r"^[A-Za-z0-9_-]{32,}$")
DEVICE_TOKEN_RE = re.compile(r'"deviceToken"\s*:\s*"([^"]*)"')
PLACEHOLDERS = {"", "<device-token>", "<token>", "example-device-token"}
PLACEHOLDER_MARKERS = (
    "example",
    "placeholder",
    "your",
    "xxx",
    "dummy",
    "fake",
    "redacted",
    "changeme",
    "<",
    ">",
    "...",
)

SECRET_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("private key block", re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----")),
    ("Google API key", re.compile(r"AIza[0-9A-Za-z_-]{35}")),
    (
        "OpenAI/DeepSeek/Anthropic API key",
        re.compile(r"\bsk-(?:ant-|proj-)?[A-Za-z0-9_-]{20,}\b"),
    ),
    ("GitHub token", re.compile(r"\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36,}\b")),
    ("GitHub fine-grained token", re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b")),
    ("AWS access key", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
    ("Slack token", re.compile(r"\bxox[baprs]-[A-Za-z0-9-]{10,}\b")),
    ("NVIDIA NIM key", re.compile(r"\bnvapi-[A-Za-z0-9_-]{20,}\b")),
)

SECRET_FILE_NAMES = {
    "keystore.properties",
    "signing.properties",
    "release.properties",
    ".env",
    "release.keystore.b64",
}
SECRET_FILE_SUFFIXES = (".jks", ".keystore", ".p12", ".pfx", ".pem", ".key", ".b64")
SECRET_FILE_RE = re.compile(
    r"\.(jks|keystore|p12|pfx|pem)(\..*)?$|\."
    r"(key|b64)\.(bak|old|orig|backup|copy|tmp|save|new|[0-9]+|gpg|asc)$"
)
IGNORED_DIRS = {
    ".git",
    ".gradle",
    ".venv",
    "build",
    "dist",
    "node_modules",
    "__pycache__",
    ".pytest_cache",
}
MAX_SCAN_BYTES = 2 * 1024 * 1024


def _is_placeholder(value: str) -> bool:
    lowered = value.lower()
    return value in PLACEHOLDERS or any(marker in lowered for marker in PLACEHOLDER_MARKERS)


def _tracked_files() -> list[Path]:
    try:
        result = subprocess.run(
            ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
            cwd=ROOT,
            check=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
        )
    except (OSError, subprocess.CalledProcessError):
        files: list[Path] = []
        for path in ROOT.rglob("*"):
            if not path.is_file():
                continue
            if any(part in IGNORED_DIRS for part in path.relative_to(ROOT).parts):
                continue
            files.append(path)
        return sorted(files)
    names = [name for name in result.stdout.decode("utf-8").split("\0") if name]
    return sorted(ROOT / name for name in names)


def _read_text(path: Path) -> str | None:
    try:
        data = path.read_bytes()
    except OSError:
        return None
    # Бинарные файлы (с NUL) пропускаем; текстовые сканируем целиком,
    # включая большие и не-UTF-8 (cp1251 и т.п.), чтобы секрет не проскочил.
    if b"\0" in data[:8192]:
        return None
    return data.decode("utf-8", errors="replace")


def main() -> int:
    errors: list[str] = []
    for path in _tracked_files():
        rel = path.relative_to(ROOT).as_posix()
        name = path.name.lower()
        is_env_variant = name.startswith(".env.") and name != ".env.example"
        is_secret_name = (
            name in SECRET_FILE_NAMES
            or name.endswith(SECRET_FILE_SUFFIXES)
            or SECRET_FILE_RE.search(name) is not None
            or is_env_variant
        )
        if is_secret_name:
            errors.append(f"{rel}: secret/keystore file must not be tracked")
            continue

        if not path.is_file():
            continue
        text = _read_text(path)
        if text is None:
            continue

        for match in DEVICE_TOKEN_RE.finditer(text):
            value = match.group(1)
            if _is_placeholder(value):
                continue
            if TOKEN_RE.match(value):
                errors.append(f"{rel}: token-shaped deviceToken")

        for label, pattern in SECRET_PATTERNS:
            for match in pattern.finditer(text):
                if _is_placeholder(match.group(0)):
                    continue
                errors.append(f"{rel}: {label}")

    if errors:
        print("\n".join(errors), file=sys.stderr)
        print("Replace secrets with placeholders; never commit real keys or keystores.", file=sys.stderr)
        return 1
    print("no secrets found")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
