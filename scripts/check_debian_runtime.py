#!/usr/bin/env python3
"""Verify pinned PRoot native binaries used by the embedded Debian runtime."""

from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "tools" / "debian-runtime.json"
JNI = ROOT / "app" / "src" / "main" / "jniLibs"

EXPECTED_ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
EXPECTED_FILES = {
    "libproot.so",
    "libproot_loader.so",
    "libtalloc.so",
    "libandroid-shmem.so",
}


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> int:
    if not MANIFEST.is_file():
        fail(f"missing {MANIFEST}")
    data = json.loads(MANIFEST.read_text(encoding="utf-8"))
    entries = data.get("files")
    if not isinstance(entries, list):
        fail("manifest has no files list")

    seen: set[tuple[str, str]] = set()
    for entry in entries:
        abi = entry.get("abi")
        name = entry.get("file")
        if abi not in EXPECTED_ABIS:
            fail(f"unexpected ABI {abi!r}")
        if name not in EXPECTED_FILES:
            fail(f"unexpected file {name!r}")
        key = (abi, name)
        if key in seen:
            fail(f"duplicate entry {key}")
        seen.add(key)
        path = JNI / abi / name
        if not path.is_file():
            fail(f"missing {path.relative_to(ROOT)}")
        actual = sha256(path)
        if actual != entry.get("sha256"):
            fail(f"SHA mismatch for {path.relative_to(ROOT)}: {actual}")
        if path.stat().st_size != int(entry.get("bytes", -1)):
            fail(f"size mismatch for {path.relative_to(ROOT)}")

    missing = {
        (abi, name)
        for abi in EXPECTED_ABIS
        for name in EXPECTED_FILES
        if (abi, name) not in seen
    }
    if missing:
        fail(f"manifest is missing {sorted(missing)}")

    print(f"Debian runtime OK: {len(seen)} files, {len(EXPECTED_ABIS)} ABIs")
    return 0


if __name__ == "__main__":
    sys.exit(main())
