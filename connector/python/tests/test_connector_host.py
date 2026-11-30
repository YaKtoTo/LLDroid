from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import sys
from pathlib import Path

import pytest
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from lldroid_connector import ConnectorError, ConnectorHost, TokenStore  # noqa: E402

PAIRING_CODE = "123456"
DEVICE_TOKEN = "tok-test-1"


def hello_result(token: str | None = None) -> dict:
    result = {
        "protocolVersion": "0.1",
        "deviceId": "dev-1",
        "deviceName": "Test device",
        "capabilities": ["ui.snapshot", "input.tap", "screen.capture"],
        "permissions": ["accessibility.read", "accessibility.actions"],
        "limits": {
            "maxFrameBytes": 4194304,
            "maxScreenshotBytes": 8388608,
            "requestTimeoutMs": 30000,
        },
    }
    if token:
        result["deviceToken"] = token
    return result


def snapshot_result() -> dict:
    return {
        "snapshotId": 7,
        "capturedAt": "2026-11-30T00:00:00Z",
        "foregroundPackage": "com.example.app",
        "screen": {"width": 1080, "height": 2400, "rotation": 0, "densityDpi": 420},
        "nodes": [
            {
                "nodeId": "n0",
                "parentId": None,
                "className": "android.widget.TextView",
                "packageName": "com.example.app",
                "text": "Hello",
                "contentDescription": "",
                "hintText": "",
                "bounds": {"left": 0, "top": 0, "right": 500, "bottom": 100},
                "clickable": False,
                "editable": False,
                "focused": False,
                "enabled": True,
                "visible": True,
                "protected": False,
                "depth": 0,
            },
            {
                "nodeId": "n1",
                "parentId": "n0",
                "className": "android.widget.EditText",
                "packageName": "com.example.app",
                "text": "[redacted]",
                "contentDescription": "[redacted]",
                "hintText": "[redacted]",
                "bounds": {"left": 0, "top": 120, "right": 500, "bottom": 220},
                "clickable": True,
                "editable": True,
                "focused": True,
                "enabled": True,
                "visible": True,
                "protected": True,
                "depth": 1,
            },
        ],
        "treeHash": "abc",
        "truncated": False,
    }


async def mock_device(
    websocket,
    *,
    token: str = DEVICE_TOKEN,
    pairing: str = PAIRING_CODE,
    tap_error: str | None = None,
    send_event: bool = False,
    capture_data: bytes = b"png-bytes",
) -> None:
    try:
        hello = json.loads(await websocket.recv())
        params = hello.get("params", {})
        if params.get("pairingCode") == pairing:
            await websocket.send(
                json.dumps(
                    {
                        "jsonrpc": "2.0",
                        "id": hello["id"],
                        "result": hello_result(token),
                    },
                ),
            )
        elif params.get("deviceToken") == token:
            await websocket.send(
                json.dumps(
                    {"jsonrpc": "2.0", "id": hello["id"], "result": hello_result()},
                ),
            )
        else:
            await websocket.send(
                json.dumps(
                    {
                        "jsonrpc": "2.0",
                        "id": hello["id"],
                        "error": {
                            "code": -32001,
                            "message": "Authentication failed",
                            "data": {"code": "UNAUTHORIZED", "retryable": False},
                        },
                    },
                ),
            )
            return
        if send_event:
            await websocket.send(
                json.dumps(
                    {
                        "jsonrpc": "2.0",
                        "method": "event.connection",
                        "params": {"status": "connected"},
                    },
                ),
            )
        async for raw in websocket:
            request = json.loads(raw)
            method = request.get("method")
            if method == "connector.ping":
                result: dict = {"time": "2026-11-30T00:00:00Z", "uptimeMs": 5}
            elif method == "ui.snapshot":
                result = snapshot_result()
            elif method == "screen.capture":
                digest = hashlib.sha256(capture_data).hexdigest()
                result = {
                    "artifactId": "art-1",
                    "mimeType": "image/png",
                    "sizeBytes": len(capture_data),
                    "sha256": digest,
                    "capturedAt": "2026-11-30T00:00:00Z",
                    "foregroundPackage": "com.example.app",
                }
            elif method == "artifact.read":
                offset = int(request["params"].get("offset", 0))
                chunk = capture_data[offset : offset + 4]
                result = {
                    "id": "art-1",
                    "offset": offset,
                    "nextOffset": offset + len(chunk),
                    "eof": offset + len(chunk) >= len(capture_data),
                    "dataBase64": base64.b64encode(chunk).decode(),
                }
            elif method == "input.tap":
                if tap_error:
                    await websocket.send(
                        json.dumps(
                            {
                                "jsonrpc": "2.0",
                                "id": request["id"],
                                "error": {
                                    "code": -32007,
                                    "message": "Snapshot is stale",
                                    "data": {
                                        "code": tap_error,
                                        "retryable": True,
                                    },
                                },
                            },
                        ),
                    )
                    continue
                result = {"ok": True}
            else:
                result = {"ok": True}
            await websocket.send(
                json.dumps({"jsonrpc": "2.0", "id": request["id"], "result": result}),
            )
    except ConnectionClosed:
        pass


async def run_device(host: ConnectorHost, **kwargs) -> None:
    async with connect(f"ws://127.0.0.1:{host.port}") as websocket:
        await mock_device(websocket, **kwargs)


@pytest.mark.asyncio
async def test_pairing_stores_token(tmp_path: Path) -> None:
    token_file = tmp_path / "token.json"
    host = ConnectorHost(
        host="127.0.0.1",
        port=0,
        token_file=token_file,
        pairing_code=PAIRING_CODE,
    )
    await host.start()
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        assert session.info is not None
        assert session.info.device_id == "dev-1"
        saved = TokenStore(token_file).load()
        assert saved["token"] == DEVICE_TOKEN
        assert await session.ping()
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_stored_token_is_reused(tmp_path: Path) -> None:
    token_file = tmp_path / "token.json"
    TokenStore(token_file).save(DEVICE_TOKEN, "dev-1", "ws://127.0.0.1")
    host = ConnectorHost(host="127.0.0.1", port=0, token_file=token_file)
    await host.start()
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        assert session.info is not None
        assert session.info.device_token is None
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_snapshot_parsing_and_redaction(tmp_path: Path) -> None:
    host = ConnectorHost(
        host="127.0.0.1",
        port=0,
        token_file=tmp_path / "token.json",
        pairing_code=PAIRING_CODE,
    )
    await host.start()
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        snapshot = await session.ui_snapshot()
        assert snapshot.snapshot_id == 7
        assert snapshot.foreground_package == "com.example.app"
        assert len(snapshot.nodes) == 2
        protected = snapshot.nodes[1]
        assert protected.protected is True
        assert protected.text == "[redacted]"
        assert protected.bounds.center == (250, 170)
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_device_error_is_mapped(tmp_path: Path) -> None:
    host = ConnectorHost(
        host="127.0.0.1",
        port=0,
        token_file=tmp_path / "token.json",
        pairing_code=PAIRING_CODE,
    )
    await host.start()
    task = asyncio.create_task(run_device(host, tap_error="SNAPSHOT_STALE"))
    try:
        session = await host.wait_for_device(5)
        with pytest.raises(ConnectorError) as info:
            await session.tap(7, 10, 10)
        assert info.value.code == "SNAPSHOT_STALE"
        assert info.value.retryable is True
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_events_are_dispatched(tmp_path: Path) -> None:
    host = ConnectorHost(
        host="127.0.0.1",
        port=0,
        token_file=tmp_path / "token.json",
        pairing_code=PAIRING_CODE,
    )
    await host.start()
    task = asyncio.create_task(run_device(host, send_event=True))
    try:
        session = await host.wait_for_device(5)
        event = await session.next_event(2)
        assert event.method == "event.connection"
        assert event.params["status"] == "connected"
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_artifact_is_downloaded_and_verified(tmp_path: Path) -> None:
    host = ConnectorHost(
        host="127.0.0.1",
        port=0,
        token_file=tmp_path / "token.json",
        pairing_code=PAIRING_CODE,
    )
    await host.start()
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        artifact = await session.screen_capture()
        assert artifact.data == b"png-bytes"
        assert artifact.sha256 == hashlib.sha256(b"png-bytes").hexdigest()
    finally:
        await host.stop()
        await task
