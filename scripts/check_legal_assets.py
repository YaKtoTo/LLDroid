#!/usr/bin/env python3
"""Check that legal assets exist and are packaged into the APK."""

from __future__ import annotations

import sys
import zipfile
from pathlib import Path

ASSETS = (
    "assets/legal/LICENSE",
    "assets/legal/NOTICE",
    "assets/legal/THIRD_PARTY_NOTICES.txt",
)

MARKERS = (
    "Apache License",
    "MIT License",
    "BSD 2-Clause",
    "JSON License",
    "AndroidX",
    "Kotlin",
    "OkHttp",
    "Okio",
    "commonmark",
    "autolink",
    "jsoup",
    "org.json",
    "Tesseract",
    "Leptonica",
    "Shizuku",
    "PRoot",
    "qemu-user",
    "GLib",
    "GnuTLS",
    "GNU LESSER GENERAL PUBLIC LICENSE",
    "GNU GENERAL PUBLIC LICENSE",
    "libtalloc",
    "libandroid-shmem",
    "libargp",
    "libpcre2",
    "argp 1.5.0",
    "pcre2 10.49",
    "qemu-user 11.1.4",
    "PRoot 5.1.107.104",
    "Apache Commons Compress",
)


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def main() -> None:
    if len(sys.argv) != 3:
        print("usage: check_legal_assets.py <repo-root> <apk>", file=sys.stderr)
        raise SystemExit(2)

    root = Path(sys.argv[1])
    apk = Path(sys.argv[2])
    legal_dir = root / "app" / "src" / "main" / "assets" / "legal"

    for name in ("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.txt"):
        path = legal_dir / name
        if not path.is_file():
            fail(f"missing source asset: {path}")
        data = path.read_bytes()
        if data.startswith(b"\xef\xbb\xbf"):
            fail(f"{path} has a UTF-8 BOM")
        if name.endswith(".txt") and not data.strip():
            fail(f"{path} is empty")

    if (legal_dir / "LICENSE").read_bytes() != (root / "LICENSE").read_bytes():
        fail("app/src/main/assets/legal/LICENSE differs from the root LICENSE")
    if (legal_dir / "NOTICE").read_bytes() != (root / "NOTICE").read_bytes():
        fail("app/src/main/assets/legal/NOTICE differs from the root NOTICE")

    # The app version is intentionally not pinned in the notices header:
    # the file describes dependencies, which do not change with every release.
    header = (legal_dir / "THIRD_PARTY_NOTICES.txt").read_text(
        encoding="utf-8", errors="replace"
    ).splitlines()[:3]
    if any(line.strip().lower().startswith("version:") for line in header):
        fail("THIRD_PARTY_NOTICES.txt must not pin an app version in the header")

    if not apk.is_file():
        fail(f"APK not found: {apk}")

    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        for asset in ASSETS:
            if asset not in names:
                fail(f"{asset} is not packaged in the APK")
            packaged = archive.read(asset)
            source = (root / "app" / "src" / "main" / asset).read_bytes()
            if packaged != source:
                fail(f"{asset} in APK differs from the source file")
        notices = archive.read("assets/legal/THIRD_PARTY_NOTICES.txt").decode("utf-8")

    lowered = notices.lower()
    missing = [marker for marker in MARKERS if marker.lower() not in lowered]
    if missing:
        fail("THIRD_PARTY_NOTICES.txt is missing markers: " + ", ".join(missing))

    # Сверяем версии ключевых runtime-зависимостей с build.gradle.kts и манифестом
    # Debian runtime, чтобы бамп зависимости без обновления notices не проходил зелёным.
    gradle = (root / "app" / "build.gradle.kts").read_text(encoding="utf-8", errors="replace")
    import re
    for group, artifact, version in re.findall(r'"([\w.\-]+):([\w.\-]+):([^"]+)"', gradle):
        if group.startswith("androidx") or group == "junit" or group == "org.json":
            continue
        if version and version not in notices:
            fail(f"THIRD_PARTY_NOTICES.txt does not mention {group}:{artifact}:{version}")
    runtime = (root / "tools" / "debian-runtime.json").read_text(encoding="utf-8", errors="replace")
    for expected in ("11.1.4", "5.1.107.104", "10.49", "1.5.0"):
        if expected in runtime and expected not in notices:
            fail(f"THIRD_PARTY_NOTICES.txt does not mention pinned runtime version {expected}")

    print("legal assets OK")


if __name__ == "__main__":
    main()
