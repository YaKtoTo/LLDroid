"""Minimal external agent: observe the screen and tap a matching node.

The device must already be paired (run `lldroid-connector pair` once) and the
connector must be enabled in LLDroid settings.
"""

from __future__ import annotations

import asyncio

from lldroid_connector import ConnectorHost


async def main() -> None:
    async with ConnectorHost(port=8765) as host:
        print(f"Waiting for LLDroid on {host.url}")
        session = await host.wait_for_device(timeout=120)
        if session.info is not None:
            print(f"Device: {session.info.device_name} ({session.info.device_id})")
            print(f"Capabilities: {', '.join(session.info.capabilities)}")

        snapshot = await session.ui_snapshot(max_nodes=150)
        print(
            f"Snapshot {snapshot.snapshot_id}: {snapshot.foreground_package}, "
            f"{len(snapshot.nodes)} nodes",
        )

        target = next(
            (
                node
                for node in snapshot.nodes
                if node.clickable and "settings" in node.text.lower()
            ),
            None,
        )
        if target is None:
            target = next((node for node in snapshot.nodes if node.clickable), None)

        if target is not None:
            x, y = target.bounds.center
            print(f"Tap {target.node_id}: ({x}, {y})")
            ok = await session.tap(snapshot.snapshot_id, x, y)
            print(f"Tap result: {ok}")
        else:
            print("No clickable node found")

        artifact = await session.screen_capture()
        print(
            f"Screenshot {artifact.artifact_id}: {artifact.size_bytes} bytes, "
            f"sha256={artifact.sha256}",
        )


if __name__ == "__main__":
    asyncio.run(main())
