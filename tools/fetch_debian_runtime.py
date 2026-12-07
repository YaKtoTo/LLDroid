#!/usr/bin/env python3
"""Fetch PRoot runtime binaries for the embedded Debian environment.

Downloads pinned Termux .deb packages, verifies their SHA-256, extracts the
executables/shared libraries and places them into app/src/main/jniLibs/<abi>/.

Android only extracts files named lib*.so from jniLibs, so the proot executable
and its loader are stored under such names.

The binaries are unmodified. See docs/DEBIAN.md and THIRD_PARTY_NOTICES.txt.
"""

from __future__ import annotations

import hashlib
import io
import json
import os
import struct
import sys
import tarfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / "build" / "debian-runtime-cache"
OUT = ROOT / "app" / "src" / "main" / "jniLibs"
MANIFEST = ROOT / "tools" / "debian-runtime.json"

VERSION = {
    "proot": "5.1.107.104",
    "talloc": "2.5.0",
    "shmem": "0.7",
}

# Termux package pool paths (pinned version, not "latest").
URLS = {
    "proot": "https://packages.termux.dev/apt/termux-main/pool/main/p/proot/"
    "proot_{version}_{termux_abi}.deb",
    "talloc": "https://packages.termux.dev/apt/termux-main/pool/main/libt/libtalloc/"
    "libtalloc_{version}_{termux_abi}.deb",
    "shmem": "https://packages.termux.dev/apt/termux-main/pool/main/liba/libandroid-shmem/"
    "libandroid-shmem_{version}_{termux_abi}.deb",
}

# SHA-256 of the pinned .deb files.
DEB_SHA256 = {
    ("proot", "aarch64"): "deecd14c8f2e05f2235d9edddc211ba288033091e10dbc06c0619a5af6f064db",
    ("proot", "arm"): "d5117623f77031659bc5c9c356a54a7e2fe14759428348b01655845bf7c44f5c",
    ("proot", "i686"): "abef39d022a3620004e01946052b3229dc7654db2ed0c59c9f579ec7c36a9c36",
    ("proot", "x86_64"): "4d921259207f8eb12e454771de21591427233a8a06cdd1352a33673d658d0eef",
    ("talloc", "aarch64"): "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7",
    ("talloc", "arm"): "98ace4f1fcbb04b75e859a12b689a9ae4ac91ff8fd34ab221e5359c95ba47f52",
    ("talloc", "i686"): "7994c6c6ec74a117630f5e8e88273bd701c4e475e638b69826879a32916f5e64",
    ("talloc", "x86_64"): "b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530",
    ("shmem", "aarch64"): "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6",
    ("shmem", "arm"): "5832fd11dca9be2a288dd8fbc2b2799b289c812c7a8764f1f8234c425aa64ce5",
    ("shmem", "i686"): "e9ccecee1aeed7dd70ac93bf44a6ba1bf6d4cb9559aabeb086acdc89accb4ba4",
    ("shmem", "x86_64"): "ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797",
}

# ABI mapping: Android ABI -> (Termux ABI, ELF class, ELF machine).
ABIS = {
    "arm64-v8a": ("aarch64", 2, 183),   # ELFCLASS64, EM_AARCH64
    "armeabi-v7a": ("arm", 1, 40),       # ELFCLASS32, EM_ARM
    "x86": ("i686", 1, 3),               # ELFCLASS32, EM_386
    "x86_64": ("x86_64", 2, 62),         # ELFCLASS64, EM_X86_64
}

# Destination name inside jniLibs, and the source suffix inside the .deb.
FILES = {
    "libproot.so": "/bin/proot",
    "libproot_loader.so": "/libexec/proot/loader",
    "libtalloc.so": f"/lib/libtalloc.so.{VERSION['talloc']}",
    "libandroid-shmem.so": "/lib/libandroid-shmem.so",
}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_ar(data: bytes) -> dict[str, bytes]:
    if not data.startswith(b"!<arch>\n"):
        raise ValueError("not an ar archive")
    members: dict[str, bytes] = {}
    off = 8
    while off + 60 <= len(data):
        header = data[off:off + 60]
        name = header[0:16].decode("utf-8", "replace").strip().rstrip("/")
        size_field = header[48:58].decode("ascii", "replace").strip()
        if not size_field:
            break
        size = int(size_field)
        body = data[off + 60:off + 60 + size]
        members[name] = body
        off += 60 + size
        if size % 2:
            off += 1
    return members


def tar_bytes(members: dict[str, bytes], prefix: str) -> bytes:
    for name, body in members.items():
        if name.startswith(prefix):
            return body
    raise ValueError(f"missing {prefix} in .deb")


def elf_header(data: bytes) -> tuple[int, int]:
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    elf_class = data[4]
    endian = "<" if data[5] == 1 else ">"
    machine = struct.unpack_from(endian + "H", data, 18)[0]
    return elf_class, machine


def find_member(tf: tarfile.TarFile, suffix: str) -> tarfile.TarInfo:
    for member in tf.getmembers():
        if member.name.endswith(suffix) and member.isfile():
            return member
    raise ValueError(f"missing {suffix} in data.tar")


def fetch(name: str, termux_abi: str) -> bytes:
    url = URLS[name].format(version=VERSION[name], termux_abi=termux_abi)
    CACHE.mkdir(parents=True, exist_ok=True)
    path = CACHE / f"{name}_{termux_abi}.deb"
    expected = DEB_SHA256[(name, termux_abi)]
    if path.exists():
        data = path.read_bytes()
        if sha256(data) == expected:
            return data
        path.unlink()
    print(f"download {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "LLDroid-build"})
    with urllib.request.urlopen(req, timeout=120) as resp:
        data = resp.read()
    actual = sha256(data)
    if actual != expected:
        raise SystemExit(f"SHA-256 mismatch for {path.name}: {actual} != {expected}")
    path.write_bytes(data)
    return data


def extract_abi(android_abi: str) -> list[dict[str, str]]:
    termux_abi, want_class, want_machine = ABIS[android_abi]
    debs = {name: fetch(name, termux_abi) for name in VERSION}
    out_dir = OUT / android_abi
    out_dir.mkdir(parents=True, exist_ok=True)
    result: list[dict[str, str]] = []
    for dest_name, suffix in FILES.items():
        if dest_name == "libtalloc.so":
            name = "talloc"
        elif dest_name == "libandroid-shmem.so":
            name = "shmem"
        else:
            name = "proot"
        members = parse_ar(debs[name])
        data_tar = tar_bytes(members, "data.tar")
        with tarfile.open(fileobj=io.BytesIO(data_tar), mode="r:*") as tf:
            member = find_member(tf, suffix)
            fileobj = tf.extractfile(member)
            assert fileobj is not None
            data = fileobj.read()
        elf_class, machine = elf_header(data)
        if elf_class != want_class or machine != want_machine:
            raise SystemExit(
                f"{dest_name}: ELF class/machine {elf_class}/{machine} does not match "
                f"{android_abi} ({want_class}/{want_machine})"
            )
        dest = out_dir / dest_name
        dest.write_bytes(data)
        if os.name == "posix":
            dest.chmod(0o755)
        result.append(
            {
                "abi": android_abi,
                "file": dest_name,
                "bytes": str(len(data)),
                "sha256": sha256(data),
                "source": f"{name} {VERSION[name]} ({termux_abi})",
            }
        )
        print(f"  {android_abi:12} {dest_name:24} {len(data):8} bytes  {sha256(data)[:16]}…")
    return result


def main() -> int:
    entries: list[dict[str, str]] = []
    for abi in ABIS:
        print(f"[{abi}]")
        entries.extend(extract_abi(abi))
    manifest = {
        "comment": "Pinned Termux binaries for the embedded Debian runtime. "
        "Run tools/fetch_debian_runtime.py to refresh.",
        "versions": VERSION,
        "packages": [
            {
                "name": name,
                "termux_abi": termux_abi,
                "url": URLS[name].format(version=VERSION[name], termux_abi=termux_abi),
                "sha256": DEB_SHA256[(name, termux_abi)],
            }
            for name in VERSION
            for termux_abi in (abi[0] for abi in ABIS.values())
        ],
        "files": entries,
    }
    MANIFEST.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"wrote {MANIFEST.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
