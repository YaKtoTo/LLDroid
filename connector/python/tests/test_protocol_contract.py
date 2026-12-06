from __future__ import annotations

import base64
import json
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator
from lldroid_connector.cli import _snapshot_dict
from lldroid_connector.client import DeviceSession
from lldroid_connector.models import ConnectorError, UiSnapshot

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
EXAMPLES = PROTOCOL / "examples"

EXAMPLE_METHODS = {
    "hello": "connector.hello",
    "authenticated": "connector.authenticated",
    "cancel": "connector.cancel",
    "ping": "connector.ping",
    "getCapabilities": "connector.getCapabilities",
    "stop": "connector.stop",
    "snapshot": "ui.snapshot",
    "ui.snapshot": "ui.snapshot",
    "screen.capture": "screen.capture",
    "input.tap": "input.tap",
    "input.longPress": "input.longPress",
    "input.swipe": "input.swipe",
    "input.text": "input.text",
    "input.key": "input.key",
    "app.launch": "app.launch",
    "app.current": "app.current",
    "shell.exec": "shell.exec",
    "artifact.read": "artifact.read",
    "device.info": "device.info",
    "accessibility.status": "accessibility.status",
}
METHOD_EXAMPLES = {method: name for name, method in EXAMPLE_METHODS.items()}


def load_json(path: Path) -> Any:
    return json.loads(path.read_text(encoding="utf-8"))


@pytest.fixture(scope="module")
def protocol() -> tuple[dict[str, Any], dict[str, Any]]:
    return load_json(PROTOCOL / "lacp-0.1.schema.json"), load_json(
        PROTOCOL / "lacp-0.1.methods.json",
    )


def method_validator(main: dict[str, Any], schema: dict[str, Any]) -> Draft202012Validator:
    combined = {
        "$schema": main["$schema"],
        "$defs": main["$defs"],
        "allOf": [schema],
    }
    return Draft202012Validator(combined)


def test_every_method_has_examples(protocol: tuple[dict[str, Any], dict[str, Any]]) -> None:
    _, methods = protocol
    for method in methods["methods"]:
        if method.startswith("event."):
            assert (EXAMPLES / f"{method}.json").exists(), method
        else:
            name = METHOD_EXAMPLES[method]
            assert (EXAMPLES / f"{name}.request.json").exists(), method
            assert (EXAMPLES / f"{name}.response.json").exists(), method


def test_request_examples(protocol: tuple[dict[str, Any], dict[str, Any]]) -> None:
    main, methods = protocol
    base = Draft202012Validator(main)
    for path in sorted(EXAMPLES.glob("*.request.json")):
        message = load_json(path)
        base.validate(message)
        name = path.name.removesuffix(".request.json")
        method = EXAMPLE_METHODS.get(name, name)
        schema = methods["methods"][method]["params"]
        method_validator(main, schema).validate(message.get("params", {}))


def test_response_examples(protocol: tuple[dict[str, Any], dict[str, Any]]) -> None:
    main, methods = protocol
    base = Draft202012Validator(main)
    for path in sorted(EXAMPLES.glob("*.response.json")):
        if path.name == "error.response.json":
            base.validate(load_json(path))
            continue
        message = load_json(path)
        base.validate(message)
        name = path.name.removesuffix(".response.json")
        method = EXAMPLE_METHODS.get(name, name)
        schema = methods["methods"][method]["result"]
        method_validator(main, schema).validate(message["result"])


def test_event_examples(protocol: tuple[dict[str, Any], dict[str, Any]]) -> None:
    main, methods = protocol
    base = Draft202012Validator(main)
    for path in sorted(EXAMPLES.glob("event.*.json")):
        message = load_json(path)
        base.validate(message)
        method = path.stem
        schema = methods["methods"][method]["params"]
        method_validator(main, schema).validate(message["params"])


def test_cli_uses_camel_case(protocol: tuple[dict[str, Any], dict[str, Any]]) -> None:
    _, _ = protocol
    snapshot = UiSnapshot.from_dict(
        load_json(EXAMPLES / "ui.snapshot.response.json")["result"],
    )
    data = _snapshot_dict(snapshot)
    assert data["snapshotId"] == snapshot.snapshot_id
    assert "snapshot_id" not in data
    assert data["foregroundPackage"] == snapshot.foreground_package
    assert data["treeHash"] == snapshot.tree_hash


class FakeSession:
    def __init__(self, responses: list[dict[str, Any]]) -> None:
        self.responses = iter(responses)

    async def request(self, method: str, params: dict[str, Any], **kwargs: Any) -> dict[str, Any]:
        assert method == "artifact.read"
        return next(self.responses)


def chunk_response(**overrides: Any) -> dict[str, Any]:
    data = {
        "id": "art_1",
        "offset": 0,
        "nextOffset": 3,
        "eof": True,
        "dataBase64": base64.b64encode(b"abc").decode("ascii"),
    }
    data.update(overrides)
    return data


@pytest.mark.asyncio
async def test_artifact_bytes_accepts_valid_chunk() -> None:
    session = FakeSession([chunk_response()])
    data = await DeviceSession.artifact_bytes(session, "art_1")  # type: ignore[arg-type]
    assert data == b"abc"


@pytest.mark.asyncio
async def test_artifact_bytes_rejects_id_mismatch() -> None:
    session = FakeSession([chunk_response(id="art_2")])
    with pytest.raises(ConnectorError) as info:
        await DeviceSession.artifact_bytes(session, "art_1")  # type: ignore[arg-type]
    assert info.value.code == "ARTIFACT_CORRUPTED"


@pytest.mark.asyncio
async def test_artifact_bytes_rejects_offset_mismatch() -> None:
    session = FakeSession([chunk_response(offset=1)])
    with pytest.raises(ConnectorError) as info:
        await DeviceSession.artifact_bytes(session, "art_1")  # type: ignore[arg-type]
    assert info.value.code == "ARTIFACT_CORRUPTED"


@pytest.mark.asyncio
async def test_artifact_bytes_rejects_bad_next_offset() -> None:
    session = FakeSession([chunk_response(nextOffset=2)])
    with pytest.raises(ConnectorError) as info:
        await DeviceSession.artifact_bytes(session, "art_1")  # type: ignore[arg-type]
    assert info.value.code == "ARTIFACT_CORRUPTED"


@pytest.mark.asyncio
async def test_artifact_bytes_rejects_empty_chunk_before_eof() -> None:
    session = FakeSession(
        [chunk_response(nextOffset=0, eof=False, dataBase64="")],
    )
    with pytest.raises(ConnectorError) as info:
        await DeviceSession.artifact_bytes(session, "art_1")  # type: ignore[arg-type]
    assert info.value.code == "ARTIFACT_CORRUPTED"
