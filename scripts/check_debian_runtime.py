#!/usr/bin/env python3
"""Verify pinned PRoot/qemu native binaries used by the embedded Debian runtime."""

from __future__ import annotations

import hashlib
import json
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "tools" / "debian-runtime.json"
JNI = ROOT / "app" / "src" / "main" / "jniLibs"
ASSETS = ROOT / "app" / "src" / "main" / "assets"

EXPECTED_ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
EXPECTED_FILES = {
    "libproot.so",
    "libproot_loader.so",
    "libtalloc.so",
    "libandroid-shmem.so",
}
# 16 KB page-size devices are 64-bit only.
QEMU_ABIS = {"arm64-v8a", "x86_64"}
PAGE_16K = 0x4000
ELF_MACHINE = {
    "arm64-v8a": (2, 183),
    "x86_64": (2, 62),
    "armeabi-v7a": (1, 40),
    "x86": (1, 3),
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


def elf_header(data: bytes) -> tuple[int, int]:
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    endian = "<" if data[5] == 1 else ">"
    machine = struct.unpack_from(endian + "H", data, 18)[0]
    return data[4], machine


def elf_load_alignments(data: bytes) -> list[int]:
    """p_align of every PT_LOAD segment."""
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    is64 = data[4] == 2
    endian = "<" if data[5] == 1 else ">"
    if is64:
        phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        phentsize = struct.unpack_from(endian + "H", data, 54)[0]
        phnum = struct.unpack_from(endian + "H", data, 56)[0]
    else:
        phoff = struct.unpack_from(endian + "I", data, 28)[0]
        phentsize = struct.unpack_from(endian + "H", data, 42)[0]
        phnum = struct.unpack_from(endian + "H", data, 44)[0]
    aligns: list[int] = []
    for index in range(phnum):
        offset = phoff + index * phentsize
        if is64:
            ptype, _flags, _off, _vaddr, _paddr, _filesz, _memsz, palign = struct.unpack_from(
                endian + "IIQQQQQQ", data, offset
            )
        else:
            ptype, _off, _vaddr, _paddr, _filesz, _memsz, _flags, palign = struct.unpack_from(
                endian + "IIIIIIII", data, offset
            )
        if ptype == 1:
            aligns.append(palign)
    return aligns


def check_alignment(path: Path, page_size: int = PAGE_16K) -> None:
    try:
        aligns = elf_load_alignments(path.read_bytes())
    except (ValueError, struct.error, IndexError) as error:
        fail(f"{path.relative_to(ROOT)}: {error}")
    if not aligns:
        fail(f"{path.relative_to(ROOT)}: no PT_LOAD segments")
    if any(align < page_size for align in aligns):
        fail(
            f"{path.relative_to(ROOT)} is not {page_size // 1024} KB page aligned: "
            + ", ".join(f"0x{align:x}" for align in aligns)
        )


def check_elf_machine(path: Path, abi: str) -> None:
    want = ELF_MACHINE.get(abi)
    if want is None:
        return
    try:
        actual = elf_header(path.read_bytes())
    except (ValueError, struct.error, IndexError) as error:
        fail(f"{path.relative_to(ROOT)}: {error}")
    if actual != want:
        fail(
            f"{path.relative_to(ROOT)}: ELF class/machine {actual} does not match "
            f"{abi} {want}"
        )


def check_file(path: Path, entry: dict[str, str]) -> None:
    if not path.is_file():
        fail(f"missing {path.relative_to(ROOT)}")
    actual = sha256(path)
    if actual != entry.get("sha256"):
        fail(f"SHA mismatch for {path.relative_to(ROOT)}: {actual}")
    if path.stat().st_size != int(entry.get("bytes", -1)):
        fail(f"size mismatch for {path.relative_to(ROOT)}")


def check_proot(data: dict) -> int:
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
        check_file(path, entry)
        check_elf_machine(path, abi)
        check_alignment(path, PAGE_16K if abi in QEMU_ABIS else 0x1000)

    missing = {
        (abi, name)
        for abi in EXPECTED_ABIS
        for name in EXPECTED_FILES
        if (abi, name) not in seen
    }
    if missing:
        fail(f"manifest is missing {sorted(missing)}")
    return len(seen)


def check_qemu(data: dict) -> tuple[int, int]:
    qemu = data.get("qemu")
    if not isinstance(qemu, dict):
        fail("manifest has no qemu section")
    targets = qemu.get("targets")
    if not isinstance(targets, list) or not targets:
        fail("manifest qemu.targets is empty")
    abis = {target.get("abi") for target in targets}
    if abis != QEMU_ABIS:
        fail(f"qemu targets {sorted(abis)} != {sorted(QEMU_ABIS)}")

    total_files = 0
    total_bytes = 0
    for target in targets:
        abi = target["abi"]
        binary = target.get("binary") or {}
        path = JNI / abi / binary.get("file", "")
        check_file(path, binary)
        check_elf_machine(path, abi)
        check_alignment(path)
        total_files += 1
        total_bytes += path.stat().st_size

        assets = target.get("assets") or []
        if not assets:
            fail(f"{abi}: qemu has no bundled libraries")
        listed = {entry.get("file") for entry in assets}
        asset_dir = ASSETS / "debian" / "qemu" / abi
        if not asset_dir.is_dir():
            fail(f"missing {asset_dir.relative_to(ROOT)}")
        present = {entry.name for entry in asset_dir.iterdir() if entry.is_file()}
        if present != listed:
            fail(f"{abi}: asset set mismatch, extra={sorted(present - listed)}, "
                 f"missing={sorted(listed - present)}")
        for entry in assets:
            asset_path = asset_dir / entry["file"]
            check_file(asset_path, entry)
            check_elf_machine(asset_path, abi)
            check_alignment(asset_path)
            total_files += 1
            total_bytes += asset_path.stat().st_size

        packages = target.get("packages") or []
        if not packages:
            fail(f"{abi}: qemu provenance is empty")
        for package in packages:
            if not package.get("name") or not package.get("version"):
                fail(f"{abi}: incomplete package provenance {package!r}")
            if len(package.get("sha256", "")) != 64:
                fail(f"{abi}: bad package SHA for {package.get('name')}")

    return total_files, total_bytes


def main() -> int:
    if not MANIFEST.is_file():
        fail(f"missing {MANIFEST}")
    data = json.loads(MANIFEST.read_text(encoding="utf-8"))
    proot_files = check_proot(data)
    qemu_files, qemu_bytes = check_qemu(data)
    print(
        f"Debian runtime OK: {proot_files} PRoot files, 4 ABIs; "
        f"{qemu_files} qemu files, {qemu_bytes / (1024 * 1024):.1f} MiB"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
