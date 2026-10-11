#!/usr/bin/env python3
"""Live debug monitor for LLDroid agent via ADB logcat.

Usage:
  python scripts/debug_monitor.py               # auto: emulator > physical
  python scripts/debug_monitor.py --emulator     # force emulator
  python scripts/debug_monitor.py --physical     # force physical device
  python scripts/debug_monitor.py --device <id>  # specific device
  python scripts/debug_monitor.py --list         # show connected devices
"""

import argparse
import io
import subprocess
import sys
from datetime import datetime

TAG = "LLDroid"
LOG_FILE = "lldroid_debug.log"


def list_devices() -> list[tuple[str, str]]:
    result = subprocess.run(
        ["adb", "devices"], capture_output=True, text=True, timeout=5,
    )
    devices: list[tuple[str, str]] = []
    for line in result.stdout.strip().split("\n")[1:]:
        if "\tdevice" not in line:
            continue
        serial = line.split("\t")[0]
        dtype = "emulator" if "emulator" in serial else "physical"
        devices.append((serial, dtype))
    return devices


def format_line(line: str) -> str:
    ts = datetime.now().strftime("%H:%M:%S")
    if "PLAN:" in line:
        return f"\n{ts} [STRATEGY] {line.split('PLAN:', 1)[-1].strip()}"
    if "STEP:" in line:
        return f"\n{ts} [EXECUTE]  {line.split('STEP:', 1)[-1].strip()}"
    if "LLM:" in line:
        content = line.split("LLM:", 1)[-1].strip()
        return f"{ts} [LLM]      {content[:250]}"
    if "ACTION:" in line:
        content = line.split("ACTION:", 1)[-1].strip()
        return f"{ts} [ACTION]   {content}"
    if "VERIFY:" in line:
        content = line.split("VERIFY:", 1)[-1].strip()
        return f"{ts} [VERIFY]   {content}"
    if "STUCK:" in line:
        content = line.split("STUCK:", 1)[-1].strip()
        return f"{ts} [STUCK]    {content}"
    if "ERROR:" in line:
        content = line.split("ERROR:", 1)[-1].strip()
        return f"{ts} [ERROR]    {content}"
    if "MLKit" in line or "OCR mode" in line:
        return f"{ts} [VISION]   {line[:160]}"
    if "UI:" in line:
        content = line.split("UI:", 1)[-1][:150]
        return f"{ts} [UI]       {content}"
    if "TASK:" in line:
        content = line.split("TASK:", 1)[-1].strip()
        return f"\n{ts} [TASK]     {content}"
    return ""


def run(device: str, logfile: str) -> None:
    dtype = "emulator" if "emulator" in device else "physical"
    print("=" * 60)
    print("LLDroid Debug Monitor")
    print(f"  Device:  {device} ({dtype})")
    print(f"  Filter:  {TAG}")
    print(f"  Logfile: {logfile}")
    print("  Press Ctrl+C to stop.")
    print("=" * 60)
    print()

    with open(logfile, "w", encoding="utf-8") as log:
        log.write(f"=== LLDroid Debug Session — {datetime.now().isoformat()} ===\n")
        log.write(f"Device: {device} ({dtype})\n\n")

        proc = subprocess.Popen(
            ["adb", "-s", device, "logcat", "-v", "brief", "-s", f"{TAG}:D", "AndroidRuntime:E"],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
        )

        if proc.stdout is None:
            print("ERROR: failed to open logcat stream")
            proc.terminate()
            return

        try:
            for line in proc.stdout:
                line = line.strip()
                if not line:
                    continue
                formatted = format_line(line)
                if formatted:
                    print(formatted)
                    log.write(formatted + "\n")
                    log.flush()
                elif TAG in line:
                    ts = datetime.now().strftime("%H:%M:%S")
                    raw = f"{ts} [LOG]      {line[:200]}"
                    print(raw)
                    log.write(raw + "\n")
                    log.flush()
        except KeyboardInterrupt:
            print("\nStopping...")
        finally:
            proc.terminate()
            proc.wait()
            log.write(f"\n=== Session ended — {datetime.now().isoformat()} ===\n")

    print(f"Log saved to {logfile}")


def main() -> None:
    out = sys.stdout
    if isinstance(out, io.TextIOWrapper):
        out.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="LLDroid debug monitor")
    parser.add_argument("--device", "-d", help="Device serial (default: auto)")
    parser.add_argument("--emulator", "-e", action="store_true", help="Prefer emulator")
    parser.add_argument("--physical", "-p", action="store_true", help="Prefer physical device")
    parser.add_argument("--list", "-l", action="store_true", help="List devices and exit")
    parser.add_argument("--logfile", "-o", default=LOG_FILE,
                        help=f"Log output file (default: {LOG_FILE})")
    args = parser.parse_args()

    devices = list_devices()

    if args.list:
        if not devices:
            print("No devices connected.")
        else:
            for serial, dtype in devices:
                print(f"  {serial}  ({dtype})")
        return

    if not devices:
        print("ERROR: No devices found. Check ADB connection.")
        print("  List: adb devices")
        return

    device = args.device

    if not device:
        if args.emulator:
            emus = [s for s, t in devices if t == "emulator"]
            device = emus[0] if emus else ""
            if not device:
                print("ERROR: No emulator found. Available devices:")
                for serial, dtype in devices:
                    print(f"  {serial} ({dtype})")
                return
        elif args.physical:
            phys = [s for s, t in devices if t == "physical"]
            device = phys[0] if phys else ""
            if not device:
                print("ERROR: No physical device found. Available devices:")
                for serial, dtype in devices:
                    print(f"  {serial} ({dtype})")
                return
        else:
            emus = [s for s, t in devices if t == "emulator"]
            device = emus[0] if emus else devices[0][0]

    if not device:
        print("ERROR: No matching device.")
        return

    run(device, args.logfile)


if __name__ == "__main__":
    main()
