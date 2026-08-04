#!/usr/bin/env python3
"""Live debug monitor for LLDroid agent via ADB logcat."""

import subprocess
import sys
import time
from datetime import datetime

TAG = "LLDroid"
LOG_FILE = "lldroid_debug.log"


def get_device() -> str:
    result = subprocess.run(
        ["adb", "devices"], capture_output=True, text=True, timeout=5,
    )
    for line in result.stdout.strip().split("\n")[1:]:
        if "\tdevice" in line and "emulator" not in line:
            return line.split("\t")[0]
    return ""


def format_line(line: str) -> str:
    ts = datetime.now().strftime("%H:%M:%S")
    if "PLAN:" in line:
        return f"\n{ts} [STRATEGY] {line.split('PLAN:', 1)[-1].strip()}"
    elif "STEP:" in line:
        return f"\n{ts} [EXECUTE]  {line.split('STEP:', 1)[-1].strip()}"
    elif "LLM:" in line:
        content = line.split("LLM:", 1)[-1].strip()
        return f"{ts} [LLM]      {content[:200]}"
    elif "ACTION:" in line:
        content = line.split("ACTION:", 1)[-1].strip()
        return f"{ts} [ACTION]   {content}"
    elif "RESULT:" in line:
        content = line.split("RESULT:", 1)[-1].strip()
        return f"{ts} [RESULT]   {content}"
    elif "ERROR:" in line:
        content = line.split("ERROR:", 1)[-1].strip()
        return f"{ts} [ERROR]    {content}"
    elif "STUCK:" in line:
        content = line.split("STUCK:", 1)[-1].strip()
        return f"{ts} [STUCK]    {content}"
    elif "UI:" in line:
        content = line.split("UI:", 1)[-1][:120]
        return f"{ts} [UI]       {content}"
    return ""


def main() -> None:
    device = get_device()
    if not device:
        print("ERROR: No physical device found. Connect via USB or disable emulator.")
        print("Run: adb devices")
        return

    print("LLDroid Debug Monitor — watching logcat...")
    print(f"Device: {device}")
    print(f"Filter: {TAG}")
    print(f"Output: {LOG_FILE}")
    print("Press Ctrl+C to stop.\n")

    with open(LOG_FILE, "w", encoding="utf-8") as log:
        log.write(f"=== LLDroid Debug Session — {datetime.now().isoformat()} ===\n\n")

        proc = subprocess.Popen(
            ["adb", "-s", get_device(), "logcat", "-v", "brief"],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
        )

        try:
            for line in proc.stdout:
                line = line.strip()
                if TAG not in line:
                    continue
                formatted = format_line(line)
                if formatted:
                    print(formatted)
                    log.write(formatted + "\n")
                    log.flush()
        except KeyboardInterrupt:
            print("\nStopping...")
        finally:
            proc.terminate()
            proc.wait()
            log.write(f"\n=== Session ended — {datetime.now().isoformat()} ===\n")

    print(f"Log saved to {LOG_FILE}")


if __name__ == "__main__":
    main()
