from __future__ import annotations

import hashlib
import time
from pathlib import Path

import pytest
from lldroid_connector import ConnectorError, TokenStore

DEVICE_ID = "device-1"
URL = "ws://127.0.0.1:8765"


def test_pending_token_is_promoted_after_lost_ack(tmp_path: Path) -> None:
    store = TokenStore(tmp_path / "token.json")
    token, record = store.make_token(DEVICE_ID, URL)
    store.save_pending(
        token,
        DEVICE_ID,
        URL,
        scopes=record["scopes"],
        expires_at=record["expires_at"],
        ttl_seconds=record["ttl_seconds"],
    )
    assert "token_hash" not in store.load()
    verified = store.verify(token, DEVICE_ID)
    assert verified["expiresAt"]
    saved = store.load()
    assert saved["token_hash"] == hashlib.sha256(token.encode()).hexdigest()
    assert "pending_token_hash" not in saved


def test_expired_pending_token_is_rejected(tmp_path: Path) -> None:
    store = TokenStore(tmp_path / "token.json")
    token, _ = store.make_token(DEVICE_ID, URL)
    store.save_pending(token, DEVICE_ID, URL, expires_at=time.time() - 1)
    with pytest.raises(ConnectorError):
        store.verify(token, DEVICE_ID)


def test_wrong_device_pending_verify_does_not_poison_store(tmp_path: Path) -> None:
    store = TokenStore(tmp_path / "token.json")
    current, _ = store.make_token(DEVICE_ID, URL)
    store.save(current, DEVICE_ID, URL)
    pending, _ = store.make_token(DEVICE_ID, URL)
    store.save_pending(pending, DEVICE_ID, URL)
    before = store.load()
    with pytest.raises(ConnectorError):
        store.verify(pending, "attacker-device")
    after = store.load()
    assert after.get("token_hash") == before.get("token_hash")
    assert after.get("pending_token_hash") == before.get("pending_token_hash")
    assert after.get("device_id") == DEVICE_ID
    assert store.verify(pending, DEVICE_ID)["expiresAt"]


def test_save_clears_pending_token(tmp_path: Path) -> None:
    store = TokenStore(tmp_path / "token.json")
    pending, _ = store.make_token(DEVICE_ID, URL)
    current, _ = store.make_token(DEVICE_ID, URL)
    store.save_pending(pending, DEVICE_ID, URL)
    store.save(current, DEVICE_ID, URL)
    saved = store.load()
    assert "pending_token_hash" not in saved
    with pytest.raises(ConnectorError):
        store.verify(pending, DEVICE_ID)
    assert store.verify(current, DEVICE_ID)["expiresAt"]
