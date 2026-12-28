from __future__ import annotations

import asyncio
import base64
import hashlib
import hmac
import json
import os
import sys
import time
from dataclasses import asdict
from pathlib import Path
from typing import Any

import pytest
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from lldroid_connector import ConnectorError, ConnectorHost, TokenStore  # noqa: E402
from lldroid_connector.models import HelloResult  # noqa: E402

PAIRING_CODE = "123456"
DEVICE_TOKEN = "tok-test-1"
DEVICE_ID = "dev-1"


def hello_result(
    nonce: str,
    *,
    device_id: str = DEVICE_ID,
    auth: dict[str, Any] | None = None,
) -> dict[str, Any]:
    return {
        "protocolVersion": "0.1",
        "deviceId": device_id,
        "deviceName": "Test device",
        "capabilities": ["ui.snapshot", "input.tap", "screen.capture", "shell.exec"],
        "permissions": ["accessibility.read", "accessibility.actions", "shell.exec"],
        "limits": {
            "maxFrameBytes": 4194304,
            "maxScreenshotBytes": 8388608,
            "requestTimeoutMs": 60000,
        },
        "nonce": nonce,
        "auth": auth or {},
    }


def error_response(request_id: str, code: str, rpc_code: int, message: str) -> dict:
    return {
        "jsonrpc": "2.0",
        "id": request_id,
        "error": {
            "code": rpc_code,
            "message": message,
            "data": {"code": code, "retryable": code != "FORBIDDEN"},
        },
    }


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
    state: dict[str, Any] | None = None,
    pairing_code: str | None = PAIRING_CODE,
    device_token: str | None = None,
    device_id: str = DEVICE_ID,
    tap_error: str | None = None,
    send_event: bool = False,
    capture_data: bytes = b"png-bytes",
    hold_tap: bool = False,
    drop_ping: bool = False,
    wrong_nonce: bool = False,
    reject_hello: bool = False,
    skip_auth_ack: bool = False,
) -> None:
    state = state if state is not None else {}
    try:
        hello = json.loads(await websocket.recv())
        params = hello.get("params", {})
        state["hello_params"] = params
        nonce = str(params.get("nonce", ""))
        auth: dict[str, Any] = {}
        hello_msg = f"lacp-hello:{nonce}:{device_id}"
        if pairing_code is not None:
            auth["pairingCodeProof"] = hmac.new(
                pairing_code.encode(), hello_msg.encode(), hashlib.sha256,
            ).hexdigest()
        if device_token is not None:
            token_key = hashlib.sha256(device_token.encode()).hexdigest()
            auth["deviceTokenProof"] = hmac.new(
                token_key.encode(), hello_msg.encode(), hashlib.sha256,
            ).hexdigest()
        if reject_hello:
            await websocket.send(
                json.dumps(
                    error_response(
                        hello["id"],
                        "UNAUTHORIZED",
                        -32001,
                        "Authentication failed",
                    ),
                ),
            )
            return
        await websocket.send(
            json.dumps(
                {
                    "jsonrpc": "2.0",
                    "id": hello["id"],
                    "result": hello_result(
                        "wrong" if wrong_nonce else nonce,
                        device_id=device_id,
                        auth=auth,
                    ),
                },
            ),
        )
        if skip_auth_ack:
            return
        try:
            authenticated = json.loads(await asyncio.wait_for(websocket.recv(), 5))
        except (TimeoutError, ConnectionClosed):
            return
        if authenticated.get("method") != "connector.authenticated":
            return
        state["authenticated"] = authenticated.get("params", {})
        assert state["authenticated"].get("nonce") == nonce
        assert state["authenticated"].get("hostProof")
        token = state["authenticated"].get("deviceToken")
        if token:
            state["token"] = token
        await websocket.send(
            json.dumps(
                {
                    "jsonrpc": "2.0",
                    "id": authenticated.get("id"),
                    "result": {"saved": True},
                },
            ),
        )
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
        pending_tap: dict | None = None
        async for raw in websocket:
            request = json.loads(raw)
            if request.get("id") is not None:
                state.setdefault("request_ids", []).append(str(request["id"]))
            method = request.get("method")
            if method == "connector.authenticated":
                state["authenticated"] = request.get("params", {})
                rotated = state["authenticated"].get("deviceToken")
                if rotated:
                    state["token"] = rotated
                await websocket.send(
                    json.dumps(
                        {
                            "jsonrpc": "2.0",
                            "id": request.get("id"),
                            "result": {"saved": True},
                        },
                    ),
                )
                continue
            if method == "connector.ping" and drop_ping:
                await websocket.close()
                return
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
            elif method == "input.key":
                state["input_key_params"] = request["params"]
                result = {"ok": True, "key": request["params"].get("key", "")}
            elif method == "input.tap":
                if hold_tap:
                    pending_tap = request
                    continue
                if tap_error:
                    await websocket.send(
                        json.dumps(
                            error_response(
                                request["id"],
                                tap_error,
                                -32007,
                                "Snapshot is stale",
                            ),
                        ),
                    )
                    continue
                result = {"ok": True}
            elif method == "connector.cancel":
                state["cancel_requested"] = True
                target = str(request["params"].get("requestId", ""))
                if pending_tap is not None and str(pending_tap["id"]) == target:
                    await websocket.send(
                        json.dumps(
                            error_response(
                                pending_tap["id"],
                                "CANCELLED",
                                -32010,
                                "Request cancelled",
                            ),
                        ),
                    )
                    pending_tap = None
                    result = {"cancelled": True, "requestId": target}
                else:
                    result = {"cancelled": False, "requestId": target}
                if request.get("id") is None:
                    continue
            else:
                result = {"ok": True}
            await websocket.send(
                json.dumps({"jsonrpc": "2.0", "id": request["id"], "result": result}),
            )
    except ConnectionClosed:
        pass


async def run_device(host: ConnectorHost, *, state: dict | None = None, **kwargs) -> None:
    async with connect(host.url) as websocket:
        await mock_device(websocket, state=state, **kwargs)


async def wait_for_state(state: dict, key: str, timeout: float = 2.0) -> Any:
    deadline = asyncio.get_running_loop().time() + timeout
    while asyncio.get_running_loop().time() < deadline:
        if key in state:
            return state[key]
        await asyncio.sleep(0.01)
    raise AssertionError(f"state key {key!r} was not set")


async def wait_for_token_change(state: dict, old: str, timeout: float = 2.0) -> str:
    deadline = asyncio.get_running_loop().time() + timeout
    while asyncio.get_running_loop().time() < deadline:
        token = state.get("token")
        if token and token != old:
            return str(token)
        await asyncio.sleep(0.01)
    raise AssertionError("token was not rotated")


async def make_host(
    tmp_path: Path,
    *,
    pairing_code: str | None = PAIRING_CODE,
    host: str = "127.0.0.1",
    scopes: tuple[str, ...] = ("read",),
    token_ttl_seconds: int = 24 * 60 * 60,
    event_handler=None,
) -> ConnectorHost:
    connector = ConnectorHost(
        host=host,
        port=0,
        token_file=tmp_path / "token.json",
        pairing_code=pairing_code,
        scopes=scopes,
        token_ttl_seconds=token_ttl_seconds,
        event_handler=event_handler,
    )
    await connector.start()
    return connector


@pytest.mark.asyncio
async def test_pairing_issues_host_token_and_stores_hash(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        token = await wait_for_state(state, "token")
        assert token
        assert session.info is not None
        assert session.info.device_id == DEVICE_ID
        assert not hasattr(session.info, "device_token")
        assert host.pairing_code is None
        saved = TokenStore(tmp_path / "token.json").load()
        assert "token_hash" in saved
        assert "token" not in saved
        assert saved.get("scopes") == ["read"]
        assert TokenStore(tmp_path / "token.json").verify(token, DEVICE_ID)
        assert await session.ping()
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_first_frame_has_no_secret(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    try:
        async with connect(host.url) as websocket:
            raw = json.loads(await websocket.recv())
        assert raw["method"] == "connector.hello"
        params = raw["params"]
        assert params.get("nonce")
        assert "deviceToken" not in params
        assert "pairingCode" not in params
    finally:
        await host.stop()


@pytest.mark.asyncio
async def test_stored_token_is_reused(tmp_path: Path) -> None:
    TokenStore(tmp_path / "token.json").save(DEVICE_TOKEN, DEVICE_ID, "ws://127.0.0.1")
    host = await make_host(tmp_path, pairing_code=None)
    state: dict[str, Any] = {}
    task = asyncio.create_task(
        run_device(host, state=state, pairing_code=None, device_token=DEVICE_TOKEN),
    )
    try:
        session = await host.wait_for_device(5)
        authenticated = await wait_for_state(state, "authenticated")
        assert session.info is not None
        assert session.info.device_id == DEVICE_ID
        assert "deviceToken" not in authenticated
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_wrong_device_is_rejected(tmp_path: Path) -> None:
    TokenStore(tmp_path / "token.json").save(DEVICE_TOKEN, DEVICE_ID, "ws://127.0.0.1")
    host = await make_host(tmp_path, pairing_code=None)
    task = asyncio.create_task(
        run_device(
            host,
            pairing_code=None,
            device_token=DEVICE_TOKEN,
            device_id="dev-2",
        ),
    )
    try:
        with pytest.raises(TimeoutError):
            await host.wait_for_device(0.5)
        assert host.active_session is None
        assert TokenStore(tmp_path / "token.json").load().get("token_hash")
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_wrong_pairing_is_rejected(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host, pairing_code="000000"))
    try:
        with pytest.raises(TimeoutError):
            await host.wait_for_device(0.5)
        assert host.pairing_code == PAIRING_CODE
        assert TokenStore(tmp_path / "token.json").load() == {}
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
@pytest.mark.asyncio
async def test_auth_ack_is_required_before_pairing(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host, skip_auth_ack=True))
    try:
        with pytest.raises(TimeoutError):
            await host.wait_for_device(0.5)
        assert host.pairing_code == PAIRING_CODE
        saved = TokenStore(tmp_path / "token.json").load()
        assert "token_hash" not in saved
        assert "pending_token_hash" in saved
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_default_token_is_read_only(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        assert session.info is not None
        assert "input.tap" not in session.info.capabilities
        assert "shell.exec" not in session.info.capabilities
        assert "ui.snapshot" in session.info.capabilities
        assert TokenStore(tmp_path / "token.json").load().get("scopes") == ["read"]
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_token_ttl_is_configurable(tmp_path: Path) -> None:
    host = await make_host(tmp_path, token_ttl_seconds=3600)
    task = asyncio.create_task(run_device(host))
    try:
        await host.wait_for_device(5)
        saved = TokenStore(tmp_path / "token.json").load()
        assert saved.get("ttl_seconds") == 3600
    finally:
        await host.stop()
        await task


@pytest.mark.skipif(os.name != "posix", reason="POSIX permissions only")
def test_token_file_does_not_chmod_parent(tmp_path: Path) -> None:
    parent = tmp_path / "shared"
    parent.mkdir(mode=0o755)
    os.chmod(parent, 0o755)
    TokenStore(parent / "token.json").save(DEVICE_TOKEN, DEVICE_ID, "ws://127.0.0.1")
    assert parent.stat().st_mode & 0o777 == 0o755
    assert (parent / "token.json").stat().st_mode & 0o777 == 0o600


@pytest.mark.asyncio
async def test_command_unauthorized_does_not_clear_store(tmp_path: Path) -> None:
    TokenStore(tmp_path / "token.json").save(DEVICE_TOKEN, DEVICE_ID, "ws://127.0.0.1")
    host = await make_host(tmp_path, pairing_code=None)
    task = asyncio.create_task(
        run_device(
            host,
            pairing_code=None,
            device_token=DEVICE_TOKEN,
            tap_error="UNAUTHORIZED",
        ),
    )
    try:
        session = await host.wait_for_device(5)
        with pytest.raises(ConnectorError):
            await session.tap(7, 10, 10)
        assert TokenStore(tmp_path / "token.json").load().get("token_hash")
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_legacy_plaintext_with_hash_is_removed(tmp_path: Path) -> None:
    path = tmp_path / "token.json"
    path.write_text(
        json.dumps(
            {
                "token": DEVICE_TOKEN,
                "token_hash": hashlib.sha256(b"other").hexdigest(),
                "device_id": DEVICE_ID,
                "url": "ws://127.0.0.1",
            },
        ),
        encoding="utf-8",
    )
    record = TokenStore(path).load()
    assert "token" not in record
    assert "token" not in json.loads(path.read_text(encoding="utf-8"))


@pytest.mark.asyncio
async def test_pairing_code_expires_on_host(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    host._pairing_code_expires = 0
    task = asyncio.create_task(run_device(host))
    try:
        with pytest.raises(TimeoutError):
            await host.wait_for_device(0.5)
        assert host.pairing_code is None
        assert TokenStore(tmp_path / "token.json").load() == {}
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_wrong_nonce_is_rejected(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host, wrong_nonce=True))
    try:
        with pytest.raises(TimeoutError):
            await host.wait_for_device(0.5)
        assert TokenStore(tmp_path / "token.json").load() == {}
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_token_poisoning_is_ignored(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    task = asyncio.create_task(
        run_device(host, state=state, device_token="attacker-token"),
    )
    try:
        await host.wait_for_device(5)
        token = await wait_for_state(state, "token")
        assert token != "attacker-token"
        assert TokenStore(tmp_path / "token.json").verify(token, DEVICE_ID)
        with pytest.raises(ConnectorError):
            TokenStore(tmp_path / "token.json").verify("attacker-token", DEVICE_ID)
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_expired_token_is_rejected(tmp_path: Path) -> None:
    TokenStore(tmp_path / "token.json").save(
        DEVICE_TOKEN,
        DEVICE_ID,
        "ws://127.0.0.1",
        expires_at=time.time() - 1,
    )
    host = await make_host(tmp_path, pairing_code=None)
    task = asyncio.create_task(
        run_device(host, pairing_code=None, device_token=DEVICE_TOKEN),
    )
    try:
        with pytest.raises(TimeoutError):
            await host.wait_for_device(0.5)
        assert TokenStore(tmp_path / "token.json").load().get("token_hash")
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_token_rotation(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        old_token = await wait_for_state(state, "token")
        await host.rotate_token()
        new_token = await wait_for_token_change(state, old_token)
        assert new_token != old_token
        with pytest.raises(ConnectorError):
            TokenStore(tmp_path / "token.json").verify(old_token, DEVICE_ID)
        assert TokenStore(tmp_path / "token.json").verify(new_token, DEVICE_ID)
        assert await session.ping()
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_rotation_updates_host_capabilities(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read",))
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        assert session.info is not None
        assert "input.tap" not in session.info.capabilities
        old_token = await wait_for_state(state, "token")
        await host.rotate_token(scopes=("read", "input", "shell"))
        await wait_for_token_change(state, old_token)
        assert session.info is not None
        assert "input.tap" in session.info.capabilities
        assert "shell.exec" in session.info.capabilities
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_token_auth_renewal_sends_new_expiry(tmp_path: Path) -> None:
    old_expires = time.time() + 60
    TokenStore(tmp_path / "token.json").save(
        DEVICE_TOKEN,
        DEVICE_ID,
        "ws://127.0.0.1",
        expires_at=old_expires,
    )
    host = await make_host(tmp_path, pairing_code=None)
    state: dict[str, Any] = {}
    task = asyncio.create_task(
        run_device(host, state=state, pairing_code=None, device_token=DEVICE_TOKEN),
    )
    try:
        await host.wait_for_device(5)
        authenticated = await wait_for_state(state, "authenticated")
        assert authenticated.get("expiresAt")
        assert TokenStore(tmp_path / "token.json").load()["expires_at"] > old_expires + 3600
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_concurrent_handshake_is_busy(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    try:
        async with connect(host.url) as first:
            first_hello = json.loads(await first.recv())
            assert first_hello["method"] == "connector.hello"
            with pytest.raises(ConnectionClosed) as info:
                async with connect(host.url) as second:
                    await second.recv()
            assert info.value.rcvd is not None
            assert info.value.rcvd.code == 4009
    finally:
        await host.stop()


@pytest.mark.asyncio
async def test_bad_origin_is_rejected(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    try:
        with pytest.raises(ConnectionClosed):
            async with connect(host.url, origin="http://evil.example") as websocket:
                await websocket.recv()
    finally:
        await host.stop()


@pytest.mark.asyncio
async def test_auth_rate_limit_lockout(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    try:
        for _ in range(5):
            task = asyncio.create_task(run_device(host, pairing_code="000000"))
            with pytest.raises(TimeoutError):
                await host.wait_for_device(0.05)
            await task
        with pytest.raises(ConnectionClosed) as info:
            async with connect(host.url) as websocket:
                await websocket.recv()
        assert info.value.rcvd is not None
        assert info.value.rcvd.code == 4003
    finally:
        await host.stop()


@pytest.mark.asyncio
async def test_legacy_plaintext_token_is_migrated(tmp_path: Path) -> None:
    path = tmp_path / "token.json"
    path.write_text(
        json.dumps(
            {
                "token": DEVICE_TOKEN,
                "device_id": DEVICE_ID,
                "url": "ws://127.0.0.1",
            },
        ),
        encoding="utf-8",
    )
    store = TokenStore(path)
    record = store.load()
    assert "token" not in record
    assert record.get("token_hash")
    assert store.verify(DEVICE_TOKEN, DEVICE_ID)


@pytest.mark.asyncio
async def test_tls_is_required_outside_loopback(tmp_path: Path) -> None:
    host = ConnectorHost(
        host="0.0.0.0",
        port=0,
        token_file=tmp_path / "token.json",
        pairing_code=PAIRING_CODE,
    )
    with pytest.raises(ValueError):
        await host.start()


@pytest.mark.asyncio
async def test_cli_hello_result_has_no_token() -> None:
    info = HelloResult(
        protocol_version="0.1",
        device_id=DEVICE_ID,
        device_name="Test device",
        capabilities=("ui.snapshot",),
        permissions=("accessibility.read",),
        limits={},
    )
    assert "device_token" not in asdict(info)


@pytest.mark.asyncio
async def test_event_handler_can_call_session(tmp_path: Path) -> None:
    ready = asyncio.Event()
    done = asyncio.Event()

    async def on_event(event: Any) -> None:
        await ready.wait()
        session = host.active_session
        if session is not None:
            await session.ping()
            done.set()

    host = await make_host(tmp_path, event_handler=on_event)
    task = asyncio.create_task(run_device(host, send_event=True))
    try:
        await host.wait_for_device(5)
        ready.set()
        await asyncio.wait_for(done.wait(), 2)
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_event_handler_can_close_session(tmp_path: Path) -> None:
    ready = asyncio.Event()
    done = asyncio.Event()
    errors: list[BaseException] = []

    async def on_event(event: Any) -> None:
        await ready.wait()
        session = host.active_session
        if session is not None:
            try:
                await session.close()
            except BaseException as exc:  # noqa: BLE001 - test captures self-await
                errors.append(exc)
            finally:
                done.set()

    host = await make_host(tmp_path, event_handler=on_event)
    task = asyncio.create_task(run_device(host, send_event=True))
    try:
        await host.wait_for_device(5)
        ready.set()
        await asyncio.wait_for(done.wait(), 2)
        assert not errors
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_close_cancels_blocked_handler(tmp_path: Path) -> None:
    started = asyncio.Event()
    blocker = asyncio.Event()

    async def on_event(event: Any) -> None:
        started.set()
        await blocker.wait()

    host = await make_host(tmp_path, event_handler=on_event)
    task = asyncio.create_task(run_device(host, send_event=True))
    try:
        await host.wait_for_device(5)
        await asyncio.wait_for(started.wait(), 2)
        await asyncio.wait_for(host.stop(), 1)
    finally:
        await task


@pytest.mark.asyncio
async def test_cancelled_request_sends_connector_cancel(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read", "input", "shell"))
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state, hold_tap=True))
    try:
        session = await host.wait_for_device(5)
        pending = asyncio.create_task(
            session.request(
                "input.tap",
                {"snapshotId": 7, "x": 1, "y": 1},
                timeout=10,
            ),
        )
        await asyncio.sleep(0.1)
        pending.cancel()
        with pytest.raises(asyncio.CancelledError):
            await pending
        await wait_for_state(state, "cancel_requested", 2)
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_explicit_request_id_cannot_be_reused(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        await session.request("connector.ping", {}, request_id="l-5")
        with pytest.raises(ValueError):
            await session.request("connector.ping", {}, request_id="l-5")
        await session.ping()
        request_ids = await wait_for_state(state, "request_ids")
        assert "l-6" in request_ids
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_timeout_sends_connector_cancel(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read", "input", "shell"))
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state, hold_tap=True))
    try:
        session = await host.wait_for_device(5)
        with pytest.raises(ConnectorError) as info:
            await session.request(
                "input.tap",
                {"snapshotId": 7, "x": 1, "y": 1},
                timeout=0.2,
            )
        assert info.value.code == "TIMEOUT"
        await wait_for_state(state, "cancel_requested", 2)
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_explicit_request_id_advances_counter(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        await session.request("connector.ping", {}, request_id="l-5")
        await session.ping()
        request_ids = await wait_for_state(state, "request_ids")
        assert "l-5" in request_ids
        assert "l-6" in request_ids
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_press_key_sends_snapshot_id(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read", "input", "shell"))
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        assert await session.press_key(7, "BACK") is True
        params = await wait_for_state(state, "input_key_params")
        assert params == {"snapshotId": 7, "key": "BACK"}
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_malformed_response_frame_does_not_kill_reader(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    task = asyncio.create_task(run_device(host, state=state))
    try:
        session = await host.wait_for_device(5)
        # Send malformed non-object result/error frames; reader must survive.
        await session._ws.send(json.dumps({"jsonrpc": "2.0", "id": "x", "result": [1, 2]}))  # noqa: SLF001
        await session._ws.send(json.dumps({"jsonrpc": "2.0", "id": "y", "error": {"code": "bad"}}))  # noqa: SLF001
        assert await session.ping()
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_rpc_error_without_data_maps_standard_code(tmp_path: Path) -> None:
    from lldroid_connector.client import DeviceSession

    host = await make_host(tmp_path)
    try:
        error = DeviceSession._parse_error({"code": -32700, "message": "Parse error"})
        assert error.code == "PARSE_ERROR"
        assert error.rpc_code == -32700
    finally:
        await host.stop()


@pytest.mark.asyncio
async def test_snapshot_parsing(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        snapshot = await session.ui_snapshot()
        assert snapshot.snapshot_id == 7
        assert snapshot.foreground_package == "com.example.app"
        assert len(snapshot.nodes) == 2
        assert snapshot.nodes[1].protected is True
        assert snapshot.nodes[1].text == "[redacted]"
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_device_error_is_mapped(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read", "input", "shell"))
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
async def test_busy_error_is_mapped(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read", "input", "shell"))
    task = asyncio.create_task(run_device(host, tap_error="BUSY"))
    try:
        session = await host.wait_for_device(5)
        with pytest.raises(ConnectorError) as info:
            await session.tap(7, 10, 10)
        assert info.value.code == "BUSY"
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_cancel_in_flight_request(tmp_path: Path) -> None:
    host = await make_host(tmp_path, scopes=("read", "input", "shell"))
    task = asyncio.create_task(run_device(host, hold_tap=True))
    try:
        session = await host.wait_for_device(5)
        pending = asyncio.create_task(
            session.request(
                "input.tap",
                {"snapshotId": 7, "x": 10, "y": 10},
                request_id="req-1",
            ),
        )
        await asyncio.sleep(0.1)
        assert await session.cancel("req-1") is True
        with pytest.raises(ConnectorError) as info:
            await pending
        assert info.value.code == "CANCELLED"
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_oversized_artifact_is_rejected(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        with pytest.raises(ConnectorError) as info:
            await session.artifact_bytes("art-1", max_bytes=4)
        assert info.value.code == "ARTIFACT_TOO_LARGE"
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_events_are_dispatched(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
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
    host = await make_host(tmp_path)
    task = asyncio.create_task(run_device(host))
    try:
        session = await host.wait_for_device(5)
        artifact = await session.screen_capture()
        assert artifact.data == b"png-bytes"
        assert artifact.sha256 == hashlib.sha256(b"png-bytes").hexdigest()
    finally:
        await host.stop()
        await task


@pytest.mark.asyncio
async def test_reconnect_drops_pending_request(tmp_path: Path) -> None:
    host = await make_host(tmp_path)
    state: dict[str, Any] = {}
    first = asyncio.create_task(run_device(host, state=state, drop_ping=True))
    try:
        session = await host.wait_for_device(5)
        with pytest.raises(ConnectorError) as info:
            await session.ping()
        assert info.value.code == "CONNECTION_CLOSED"
        await first
        await asyncio.sleep(0.2)
        token = state["token"]
        second_state: dict[str, Any] = {}
        second = asyncio.create_task(
            run_device(
                host,
                state=second_state,
                pairing_code=None,
                device_token=token,
            ),
        )
        try:
            reconnected = await host.wait_for_device(5)
            assert await reconnected.ping()
        finally:
            await host.stop()
            await second
    finally:
        await host.stop()
        if not first.done():
            await first
