#!/usr/bin/env python3
"""Fail if protocol examples or docs contain token-shaped secrets.

This is a lightweight guard, not a replacement for a full secret scanner.
It intentionally never prints the matched value.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOKEN_RE = re.compile(r"^[A-Za-z0-9_-]{32,}$")
PLACEHOLDERS = {"", "<device-token>", "<token>", "example-device-token"}
TARGETS = [
    *sorted((ROOT / "connector" / "protocol" / "examples").glob("*.json")),
    ROOT / "connector" / "README.md",
    ROOT / "docs" / "connector" / "protocol.md",
    ROOT / "docs" / "connector" / "security.md",
    ROOT / "docs" / "connector" / "pairing.md",
    ROOT / "README.md",
    ROOT / "README.ru.md",
]


def main() -> int:
    errors: list[str] = []
    for path in TARGETS:
        if not path.is_file():
            continue
        text = path.read_text(encoding="utf-8")
        for match in re.finditer(r'"deviceToken"\s*:\s*"([^"]*)"', text):
            value = match.group(1)
            if value in PLACEHOLDERS:
                continue
            if TOKEN_RE.match(value):
                errors.append(f"{path.relative_to(ROOT)}: token-shaped deviceToken")
    if errors:
        print("\n".join(errors), file=sys.stderr)
        print("Replace secrets with placeholders; never commit real tokens.", file=sys.stderr)
        return 1
    print("no secrets found")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
