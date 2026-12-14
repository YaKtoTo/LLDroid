"""Live WSS check for the LLDroid connector.

Runs a loopback host with the already-paired token, waits for the device to
connect over the configured `wss://` endpoint, then verifies ping, snapshot and
read-only enforcement. It never prints the endpoint or the token.

Prerequisites:
  - the device is paired with a **read-only** token (`--scopes read`);
  - the device host URL points to a trusted `wss://` endpoint that forwards to
    this host (for example a temporary cloudflared quick tunnel);
  - the connector is enabled on the device.

Usage:
  python scripts/live_wss_probe.py
"""

from __future__ import annotations

import argparse
import asyncio

from lldroid_connector import ConnectorHost


async def run(port: int, timeout: float) -> int:
    host = ConnectorHost(host="127.0.0.1", port=port)
    await host.start()
    print("host started (loopback only)", flush=True)
    try:
        session = await host.wait_for_device(timeout)
        print("device connected over wss", flush=True)
        info = await session.device_info()
        name = getattr(info, "device_name", None) or getattr(info, "model", "?")
        print("device", name, flush=True)
        print("capabilities", sorted(session.capabilities), flush=True)
        print("ping_ok", bool(await session.ping()), flush=True)
        snapshot = await session.ui_snapshot()
        print(
            "snapshot_ok",
            snapshot.snapshot_id,
            snapshot.foreground_package,
            len(snapshot.nodes),
            flush=True,
        )
        try:
            await session.tap(snapshot.snapshot_id, 10, 10)
            print("tap_unexpected_ok", flush=True)
            return 1
        except Exception as exc:  # noqa: BLE001
            code = getattr(exc, "code", type(exc).__name__)
            print("tap_denied", code, flush=True)
            return 0 if code == "CAPABILITY_DISABLED" else 1
    finally:
        await host.stop()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--timeout", type=float, default=60.0)
    args = parser.parse_args()
    try:
        return asyncio.run(run(args.port, args.timeout))
    except TimeoutError:
        print("device did not connect before timeout", flush=True)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
