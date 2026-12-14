"""Live BUSY check for the LLDroid connector.

Runs a host on 127.0.0.1:8765, waits for the paired device, then sends two
`ui.snapshot` requests in parallel on the same DeviceSession. The Android side
serializes commands, so exactly one request must succeed and the other must
return `BUSY`.

Prerequisites:
  - the device is paired with this host (lldroid-connector pair ...);
  - `adb reverse tcp:8765 tcp:8765` is active;
  - the connector is enabled on the device.

Usage:
  python scripts/live_busy.py
  python scripts/live_busy.py --port 8765 --timeout 45
"""

from __future__ import annotations

import argparse
import asyncio
import sys

from lldroid_connector import ConnectorHost


async def run(port: int, timeout: float) -> int:
    host = ConnectorHost(host="127.0.0.1", port=port)
    await host.start()
    print(f"host started {host.url}", flush=True)
    try:
        session = await host.wait_for_device(timeout)
        print("device connected", flush=True)
        results = await asyncio.gather(
            session.request("ui.snapshot", {}),
            session.request("ui.snapshot", {}),
            return_exceptions=True,
        )
        busy = False
        for index, result in enumerate(results, 1):
            if isinstance(result, Exception):
                code = getattr(result, "code", type(result).__name__)
                print(f"result {index}: ERROR {code}: {result}", flush=True)
                if code == "BUSY":
                    busy = True
            else:
                snapshot = result.get("snapshotId", "?")
                print(f"result {index}: OK snapshotId={snapshot}", flush=True)
        print("BUSY_SEEN" if busy else "NO_BUSY", flush=True)
        return 0 if busy else 1
    finally:
        await host.stop()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--timeout", type=float, default=45.0)
    args = parser.parse_args()
    try:
        return asyncio.run(run(args.port, args.timeout))
    except TimeoutError:
        print("device did not connect before timeout", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
