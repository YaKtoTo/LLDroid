#!/usr/bin/env python3
"""Fetch PRoot and qemu runtime binaries for the embedded Debian environment.

Downloads Termux .deb packages, verifies their SHA-256, extracts the
executables/shared libraries and places them into app/src/main/jniLibs/<abi>/.

Android only extracts files named lib*.so from jniLibs, so the proot/qemu
executables and the PRoot loader are stored under such names.

On 16 KB page-size devices the 4 KB Debian userland runs through qemu-user
(see docs/DEBIAN.md). The emulator binary goes to jniLibs (it must be
executable from nativeLibraryDir); its bionic shared libraries are packaged as
assets and staged to filesDir/linux/lib at runtime under their SONAME names.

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
ASSETS = ROOT / "app" / "src" / "main" / "assets"
MANIFEST = ROOT / "tools" / "debian-runtime.json"
TERMUX_INDEX = (
    "https://packages.termux.dev/apt/termux-main/dists/stable/main/"
    "binary-{termux_abi}/Packages"
)

# qemu-user is only needed for 64-bit ABIs: 16 KB page-size Android devices are
# arm64, and the only emulator image available for testing is x86_64.
QEMU_TARGETS = {
    "arm64-v8a": {"termux_abi": "aarch64", "package": "qemu-user-aarch64"},
    "x86_64": {"termux_abi": "x86_64", "package": "qemu-user-x86-64"},
}

# bionic/Android system libraries provided by the platform, not by Termux.
SYSTEM_LIBS = {
    "libc.so",
    "libm.so",
    "libdl.so",
    "liblog.so",
    "libz.so",
    "libstdc++.so",
    "libandroid.so",
}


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


# ---------------------------------------------------------------------------
# qemu-user fallback (16 KB page-size devices)
# ---------------------------------------------------------------------------


def download(url: str, path: Path) -> bytes:
    """Downloads url into the cache path (no pinning; callers verify hashes)."""
    CACHE.mkdir(parents=True, exist_ok=True)
    if path.is_file():
        return path.read_bytes()
    print(f"download {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "LLDroid-build"})
    with urllib.request.urlopen(req, timeout=180) as resp:
        data = resp.read()
    path.write_bytes(data)
    return data


def load_termux_index(termux_abi: str, refresh: bool = False) -> dict[str, dict[str, str]]:
    path = CACHE / f"Packages-{termux_abi}"
    if refresh or not path.is_file():
        url = TERMUX_INDEX.format(termux_abi=termux_abi)
        print(f"download {url}")
        req = urllib.request.Request(url, headers={"User-Agent": "LLDroid-build"})
        with urllib.request.urlopen(req, timeout=180) as resp:
            path.write_bytes(resp.read())
    index: dict[str, dict[str, str]] = {}
    block: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        if not line.strip():
            if block.get("Package"):
                index[block["Package"]] = block
            block = {}
            continue
        if line.startswith(" ") or ":" not in line:
            continue
        key, value = line.split(":", 1)
        block[key.strip()] = value.strip()
    if block.get("Package"):
        index[block["Package"]] = block
    return index


def package_deps(fields: dict[str, str]) -> list[str]:
    result = []
    for item in fields.get("Depends", "").split(","):
        name = item.strip().split("(")[0].split("|")[0].strip()
        if name:
            result.append(name.split()[0])
    return result


def package_closure(index: dict[str, dict[str, str]], roots: list[str]) -> list[str]:
    seen: set[str] = set()
    order: list[str] = []
    stack = list(roots)
    while stack:
        name = stack.pop()
        if name in seen or name not in index:
            continue
        seen.add(name)
        order.append(name)
        stack.extend(package_deps(index[name]))
    return order


def deb_payload(deb: bytes) -> bytes:
    members = parse_ar(deb)
    return tar_bytes(members, "data.tar")


def elf_dynamic(data: bytes) -> tuple[list[str], str | None, list[int]]:
    """Returns (DT_NEEDED, DT_SONAME, PT_LOAD p_align list) for an ELF image."""
    if data[:4] != b"\x7fELF":
        return [], None, []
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
    loads: list[tuple[int, int, int]] = []
    aligns: list[int] = []
    dyn: tuple[int, int] | None = None
    for i in range(phnum):
        off = phoff + i * phentsize
        if is64:
            ptype, _flags, poff, pvaddr, _pa, pfilesz, _pm, palign = struct.unpack_from(
                endian + "IIQQQQQQ", data, off
            )
        else:
            ptype, poff, pvaddr, _pa, pfilesz, _pm, _flags, palign = struct.unpack_from(
                endian + "IIIIIIII", data, off
            )
        if ptype == 1:
            loads.append((pvaddr, poff, pfilesz))
            aligns.append(palign)
        elif ptype == 2:
            dyn = (poff, pfilesz)
    needed: list[str] = []
    soname: str | None = None
    if dyn:
        entsize = 16 if is64 else 8
        fmt = endian + ("qQ" if is64 else "iI")
        raw: list[tuple[int, int]] = []
        strtab: int | None = None
        for i in range(dyn[1] // entsize):
            tag, value = struct.unpack_from(fmt, data, dyn[0] + i * entsize)
            if tag == 0:
                break
            if tag in (1, 14):
                raw.append((tag, value))
            elif tag == 5:
                strtab = value
        if strtab is not None:
            str_off = None
            for pvaddr, poff, pfilesz in loads:
                if pvaddr <= strtab < pvaddr + pfilesz:
                    str_off = poff + (strtab - pvaddr)
                    break
            if str_off is not None:
                for tag, value in raw:
                    start = str_off + value
                    end = data.index(b"\0", start)
                    text = data[start:end].decode("utf-8", "replace")
                    if tag == 1:
                        needed.append(text)
                    else:
                        soname = text
    return needed, soname, aligns


def _manifest_pins() -> dict[str, set[tuple[str, str]]]:
    """Pinned (version, SHA256) from the checked-in manifest, if present."""
    if not MANIFEST.is_file():
        return {}
    try:
        data = json.loads(MANIFEST.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    pins: dict[str, set[tuple[str, str]]] = {}
    for target in data.get("qemu", {}).get("targets", []):
        for package in target.get("packages", []):
            name = package.get("name")
            version = package.get("version")
            digest = package.get("sha256")
            if isinstance(name, str) and isinstance(version, str) and isinstance(digest, str):
                pins.setdefault(name, set()).add((version, digest))
    return pins


_MANIFEST_PINS = _manifest_pins()


def _verify_pin(name: str, fields: dict[str, str]) -> None:
    pinned = _MANIFEST_PINS.get(name)
    if pinned and (fields.get("Version"), fields.get("SHA256")) not in pinned:
        raise SystemExit(
            f"{name}: package {fields.get('Version')} ({fields.get('SHA256')}) "
            "is not pinned in tools/debian-runtime.json; refresh the manifest explicitly"
        )


def load_termux_libs(
    packages: list[str], index: dict[str, dict[str, str]]
) -> tuple[dict[str, bytes], dict[str, bytes], dict[str, str], list[dict[str, str]]]:
    """Extracts usr/lib/*.so* from every package in the closure.

    Returns (soname -> bytes, file name -> bytes, file -> package, provenance).
    """
    by_soname: dict[str, bytes] = {}
    by_name: dict[str, bytes] = {}
    owner: dict[str, str] = {}
    provenance: list[dict[str, str]] = []
    for package in packages:
        fields = index[package]
        _verify_pin(package, fields)
        url = "https://packages.termux.dev/apt/termux-main/" + fields["Filename"]
        deb = download(url, CACHE / Path(fields["Filename"]).name)
        actual = sha256(deb)
        if actual != fields.get("SHA256"):
            raise SystemExit(f"SHA-256 mismatch for {package}: {actual}")
        provenance.append(
            {"name": package, "version": fields["Version"], "sha256": actual}
        )
        data_tar = deb_payload(deb)
        with tarfile.open(fileobj=io.BytesIO(data_tar), mode="r:*") as tf:
            for member in tf.getmembers():
                if not member.isfile():
                    continue
                rel = member.name.lstrip("./")
                prefix = "data/data/com.termux/files/usr/lib/"
                if not rel.startswith(prefix):
                    continue
                name = rel[len(prefix):]
                if "/" in name:
                    continue
                fileobj = tf.extractfile(member)
                if fileobj is None:
                    continue
                payload = fileobj.read()
                if payload[:4] != b"\x7fELF":
                    continue
                _needed, soname, _aligns = elf_dynamic(payload)
                by_name.setdefault(name, payload)
                owner.setdefault(name, package)
                if soname:
                    by_soname.setdefault(soname, payload)
                    owner.setdefault(soname, package)
    return by_soname, by_name, owner, provenance


def resolve_qemu_files(
    index: dict[str, dict[str, str]], root: str
) -> tuple[bytes, dict[str, bytes], dict[str, str], list[dict[str, str]]]:
    """Resolves the qemu executable and its DT_NEEDED library closure."""
    packages = package_closure(index, [root])
    by_soname, by_name, owner, provenance = load_termux_libs(packages, index)
    # The emulator executable itself.
    _verify_pin(root, index[root])
    deb_url = "https://packages.termux.dev/apt/termux-main/" + index[root]["Filename"]
    deb = download(deb_url, CACHE / Path(index[root]["Filename"]).name)
    if sha256(deb) != index[root].get("SHA256"):
        raise SystemExit(f"SHA-256 mismatch for {root}")
    with tarfile.open(
        fileobj=io.BytesIO(deb_payload(deb)), mode="r:*"
    ) as tf:
        binary = None
        for member in tf.getmembers():
            if member.isfile() and "/bin/qemu-" in member.name:
                fileobj = tf.extractfile(member)
                if fileobj is not None:
                    binary = fileobj.read()
                    break
    if binary is None:
        raise SystemExit(f"{root}: qemu executable not found in the package")

    selected: dict[str, bytes] = {}
    pending = list(elf_dynamic(binary)[0])
    while pending:
        name = pending.pop()
        if name in SYSTEM_LIBS or name in selected:
            continue
        payload = by_soname.get(name) or by_name.get(name)
        if payload is None:
            raise SystemExit(f"missing shared library {name} (needed by qemu)")
        selected[name] = payload
        pending.extend(elf_dynamic(payload)[0])
    return binary, selected, owner, provenance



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


def extract_qemu(android_abi: str) -> dict[str, object]:
    spec = QEMU_TARGETS[android_abi]
    want_class, want_machine = ABIS[android_abi][1], ABIS[android_abi][2]
    index = load_termux_index(spec["termux_abi"])
    root = spec["package"]
    if root not in index:
        raise SystemExit(f"{root} is not in the Termux {spec['termux_abi']} index")
    binary, libraries, owner, provenance = resolve_qemu_files(index, root)

    elf_class, machine = elf_header(binary)
    if elf_class != want_class or machine != want_machine:
        raise SystemExit(
            f"qemu ELF class/machine {elf_class}/{machine} does not match "
            f"{android_abi} ({want_class}/{want_machine})"
        )
    for align in elf_dynamic(binary)[2]:
        if align < 0x4000:
            raise SystemExit(
                f"qemu for {android_abi} is not 16 KB page aligned (p_align=0x{align:x})"
            )

    out_dir = OUT / android_abi
    out_dir.mkdir(parents=True, exist_ok=True)
    dest = out_dir / "libqemu-user.so"
    dest.write_bytes(binary)
    if os.name == "posix":
        dest.chmod(0o755)
    print(
        f"  {android_abi:12} {'libqemu-user.so':24} {len(binary):8} bytes  "
        f"{sha256(binary)[:16]}…"
    )

    assets_dir = ASSETS / "debian" / "qemu" / android_abi
    if assets_dir.exists():
        for stale in assets_dir.iterdir():
            stale.unlink()
    assets_dir.mkdir(parents=True, exist_ok=True)
    asset_entries: list[dict[str, str]] = []
    for name in sorted(libraries):
        payload = libraries[name]
        payload_class, payload_machine = elf_header(payload)
        if payload_class != want_class or payload_machine != want_machine:
            raise SystemExit(f"{name}: wrong ELF class/machine for {android_abi}")
        for align in elf_dynamic(payload)[2]:
            if align < 0x4000:
                raise SystemExit(
                    f"{name}: not 16 KB page aligned (p_align=0x{align:x})"
                )
        (assets_dir / name).write_bytes(payload)
        package = owner.get(name, root)
        asset_entries.append(
            {
                "file": name,
                "bytes": str(len(payload)),
                "sha256": sha256(payload),
                "source": f"{package} {index[package]['Version']} ({spec['termux_abi']})",
            }
        )
        print(f"  {android_abi:12} {name:24} {len(payload):8} bytes  {sha256(payload)[:16]}…")

    return {
        "abi": android_abi,
        "termux_abi": spec["termux_abi"],
        "package": root,
        "version": index[root]["Version"],
        "binary": {
            "file": "libqemu-user.so",
            "bytes": str(len(binary)),
            "sha256": sha256(binary),
        },
        "assets": asset_entries,
        "packages": sorted(provenance, key=lambda item: item["name"]),
    }


def main() -> int:
    entries: list[dict[str, str]] = []
    for abi in ABIS:
        print(f"[{abi}]")
        entries.extend(extract_abi(abi))
    qemu_targets: list[dict[str, object]] = []
    for abi in QEMU_TARGETS:
        print(f"[qemu {abi}]")
        qemu_targets.append(extract_qemu(abi))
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
        "qemu": {
            "comment": "qemu-user fallback for 16 KB page-size devices. The emulator "
            "runs the 4 KB Debian userland; libraries are staged to "
            "filesDir/linux/lib under their SONAME names.",
            "targets": qemu_targets,
        },
    }
    MANIFEST.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"wrote {MANIFEST.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
