"""Reference host adapter and JSON-RPC client for LLDroid Connector Protocol 0.1.

The Android device opens an outgoing WebSocket to this host. The host sends a
one-time nonce; the device proves a pairing code or its host-issued token; only
then does the host issue a scoped token and expose typed commands. The host never
sends the pairing code or token. No planning loop lives here.
"""

from __future__ import annotations

import asyncio
import base64
import contextlib
import hashlib
import hmac
import json
import os
import secrets
import stat
import time
from collections import defaultdict, deque
from collections.abc import Awaitable, Callable, Coroutine, Sequence
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from websockets.asyncio.server import Server, ServerConnection
from websockets.asyncio.server import serve as ws_serve
from websockets.exceptions import ConnectionClosed

from .models import (
    Artifact,
    ConnectorError,
    DeviceInfo,
    Event,
    HelloResult,
    PairingRequiredError,
    ShellResult,
    UiSnapshot,
)

MAX_FRAME_BYTES = 4 * 1024 * 1024
MAX_ARTIFACT_BYTES = 8 * 1024 * 1024
ARTIFACT_CHUNK = 256 * 1024
PROTOCOL_VERSION = "0.1"
TOKEN_TTL_SECONDS = 24 * 60 * 60
TOKEN_RENEW_WINDOW = 6 * 60 * 60
TOKEN_SCOPES = ("read",)
HELLO_TIMEOUT_SECONDS = 10.0
PAIRING_CODE_TTL_SECONDS = 5 * 60.0

EventCallback = Callable[[Event], Awaitable[None] | None]


def _default_token_path() -> Path:
    return Path.home() / ".lldroid" / "connector.json"


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _hmac_hex(key: str, message: str) -> str:
    return hmac.new(key.encode("utf-8"), message.encode("utf-8"), hashlib.sha256).hexdigest()


def _hello_message(nonce: str, device_id: str) -> str:
    return f"lacp-hello:{nonce}:{device_id}"


def _authenticated_message(
    nonce: str,
    device_id: str,
    expires_at: str,
    scopes: Sequence[str],
) -> str:
    return (
        f"lacp-authenticated:{nonce}:{device_id}:{expires_at}:"
        + ",".join(sorted(scopes))
    )


def _iso(epoch: float) -> str:
    return datetime.fromtimestamp(epoch, tz=UTC).isoformat().replace("+00:00", "Z")


def _record_public(record: dict[str, Any]) -> dict[str, Any]:
    result = dict(record)
    result["expiresAt"] = _iso(float(record["expires_at"]))
    return result


class TokenStore:
    """Stores a hash of the host-issued device token with 0600 permissions.

    The plaintext token is only known to the device. A legacy plaintext token
    file is migrated to a hash on the first load.
    """

    def __init__(self, path: str | Path | None = None) -> None:
        self.path = Path(path).expanduser().resolve() if path else _default_token_path()

    def load(self) -> dict[str, Any]:
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return {}
        if not isinstance(data, dict):
            return {}
        if "token" in data:
            legacy = str(data.pop("token"))
            if not data.get("token_hash"):
                data["token_hash"] = _hash_token(legacy)
                data.setdefault("device_id", "")
                data.setdefault("url", "")
                data.setdefault("scopes", list(TOKEN_SCOPES))
                data.setdefault("expires_at", time.time() + TOKEN_TTL_SECONDS)
                data.setdefault("ttl_seconds", TOKEN_TTL_SECONDS)
            self._write(data)
        return data

    def _write(self, payload: dict[str, Any]) -> None:
        parent = self.path.parent
        parent.mkdir(parents=True, exist_ok=True)
        # Only the default ~/.lldroid directory is chmodded. A user-provided
        # --token-file must not change permissions of its parent directory.
        if parent == _default_token_path().parent:
            with contextlib.suppress(OSError):
                os.chmod(parent, stat.S_IRWXU)
        tmp = self.path.with_name(f".{self.path.name}.{secrets.token_hex(4)}.tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                json.dump(payload, handle)
            with contextlib.suppress(OSError):
                os.chmod(tmp, stat.S_IRUSR | stat.S_IWUSR)
            os.replace(tmp, self.path)
        except Exception:
            with contextlib.suppress(OSError):
                tmp.unlink()
            raise

    def save(
        self,
        token: str,
        device_id: str,
        url: str,
        *,
        scopes: Sequence[str] | None = None,
        expires_at: float | None = None,
        ttl_seconds: int = TOKEN_TTL_SECONDS,
    ) -> None:
        record = self.load()
        record.update(
            {
                "device_id": device_id,
                "token_hash": _hash_token(token),
                "scopes": sorted(scopes or TOKEN_SCOPES),
                "expires_at": float(expires_at or time.time() + ttl_seconds),
                "ttl_seconds": int(ttl_seconds),
                "url": url,
            },
        )
        for key in (
            "pending_token_hash",
            "pending_expires_at",
            "pending_scopes",
            "pending_ttl_seconds",
            "pending_url",
            "pending_device_id",
        ):
            record.pop(key, None)
        self._write(record)

    def save_pending(
        self,
        token: str,
        device_id: str,
        url: str,
        *,
        scopes: Sequence[str] | None = None,
        expires_at: float | None = None,
        ttl_seconds: int = TOKEN_TTL_SECONDS,
    ) -> None:
        """Remember a host-issued token before the ACK.

        If the ACK is lost, the device still presents this token on the next
        hello; ``verify`` accepts it and promotes it to the current token.
        """
        record = self.load()
        record.update(
            {
                "pending_token_hash": _hash_token(token),
                "pending_expires_at": float(expires_at or time.time() + ttl_seconds),
                "pending_scopes": sorted(scopes or TOKEN_SCOPES),
                "pending_ttl_seconds": int(ttl_seconds),
                "pending_url": url,
                "pending_device_id": device_id,
            },
        )
        self._write(record)

    def make_token(
        self,
        device_id: str,
        url: str,
        *,
        scopes: Sequence[str] | None = None,
        ttl: int = TOKEN_TTL_SECONDS,
    ) -> tuple[str, dict[str, Any]]:
        token = secrets.token_urlsafe(32)
        expires_at = time.time() + ttl
        record = {
            "device_id": device_id,
            "scopes": sorted(scopes or TOKEN_SCOPES),
            "expires_at": expires_at,
            "ttl_seconds": int(ttl),
            "url": url,
        }
        return token, _record_public(record)

    def issue(
        self,
        device_id: str,
        url: str,
        *,
        scopes: Sequence[str] | None = None,
        ttl: int = TOKEN_TTL_SECONDS,
    ) -> tuple[str, dict[str, Any]]:
        token, record = self.make_token(device_id, url, scopes=scopes, ttl=ttl)
        self.save(
            token,
            device_id,
            url,
            scopes=record["scopes"],
            expires_at=record["expires_at"],
            ttl_seconds=record["ttl_seconds"],
        )
        return token, record

    def verify(
        self,
        token: str,
        device_id: str,
        *,
        renew: bool = True,
    ) -> dict[str, Any]:
        record = self.load()
        presented_hash = _hash_token(token)
        current_hash = str(record.get("token_hash", ""))
        pending_hash = str(record.get("pending_token_hash", ""))
        now = time.time()
        pending_promoted = False
        if current_hash and hmac.compare_digest(current_hash, presented_hash):
            pass
        elif pending_hash and hmac.compare_digest(pending_hash, presented_hash):
            pending_expires = float(record.get("pending_expires_at", 0))
            pending_device_id = str(record.get("pending_device_id", ""))
            # Validate every field before touching the on-disk store: a failed
            # attempt with the wrong device id must not poison pending/current tokens.
            if pending_expires <= now:
                raise ConnectorError("UNAUTHORIZED", "Authentication failed")
            if not pending_device_id or not hmac.compare_digest(
                pending_device_id, device_id,
            ):
                raise ConnectorError("UNAUTHORIZED", "Authentication failed")
            candidate = dict(record)
            candidate.update(
                {
                    "device_id": pending_device_id,
                    "token_hash": pending_hash,
                    "scopes": record.get("pending_scopes", list(TOKEN_SCOPES)),
                    "expires_at": pending_expires,
                    "ttl_seconds": record.get("pending_ttl_seconds", TOKEN_TTL_SECONDS),
                    "url": record.get("pending_url", ""),
                },
            )
            for key in (
                "pending_token_hash",
                "pending_expires_at",
                "pending_scopes",
                "pending_ttl_seconds",
                "pending_url",
                "pending_device_id",
            ):
                candidate.pop(key, None)
            record = candidate
            pending_promoted = True
        else:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        if not pending_promoted and not hmac.compare_digest(
            str(record.get("device_id", "")), device_id,
        ):
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        record.setdefault("scopes", list(TOKEN_SCOPES))
        record.setdefault("ttl_seconds", TOKEN_TTL_SECONDS)
        expires_at = float(record.get("expires_at", 0))
        if expires_at <= now:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        ttl = int(record.get("ttl_seconds", TOKEN_TTL_SECONDS))
        changed = pending_promoted
        if renew and expires_at - now < min(TOKEN_RENEW_WINDOW, ttl // 2):
            record["expires_at"] = now + ttl
            changed = True
        if changed:
            self._write(record)
        return _record_public(record)

    def clear_pending(self) -> None:
        record = self.load()
        changed = False
        for key in (
            "pending_token_hash",
            "pending_expires_at",
            "pending_scopes",
            "pending_ttl_seconds",
            "pending_url",
            "pending_device_id",
        ):
            if key in record:
                record.pop(key, None)
                changed = True
        if changed:
            self._write(record)

    def current_key(self) -> str:
        """Token-hash verifier key for the active token, or raise."""
        record = self.load()
        key = str(record.get("token_hash", ""))
        if not key:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        return key

    def verify_proof(
        self,
        proof: str,
        message: str,
        device_id: str,
        *,
        renew: bool = True,
    ) -> tuple[dict[str, Any], str]:
        """Verify HMAC(secret_key, message) for current or pending token.

        The host stores only token hashes; the device derives the HMAC key by
        hashing its token, so the plaintext token never leaves the device.
        Returns the public record and the verifier key used.
        """
        record = self.load()
        now = time.time()
        current_hash = str(record.get("token_hash", ""))
        pending_hash = str(record.get("pending_token_hash", ""))
        matched_kind: str | None = None
        verifier_key = ""
        if current_hash and hmac.compare_digest(proof, _hmac_hex(current_hash, message)):
            matched_kind = "current"
            verifier_key = current_hash
        elif pending_hash and hmac.compare_digest(
            proof, _hmac_hex(pending_hash, message),
        ):
            matched_kind = "pending"
            verifier_key = pending_hash
        if matched_kind is None:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        if matched_kind == "current":
            if not hmac.compare_digest(str(record.get("device_id", "")), device_id):
                raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        else:
            pending_expires = float(record.get("pending_expires_at", 0))
            pending_device_id = str(record.get("pending_device_id", ""))
            if pending_expires <= now:
                raise ConnectorError("UNAUTHORIZED", "Authentication failed")
            if not pending_device_id or not hmac.compare_digest(
                pending_device_id, device_id,
            ):
                raise ConnectorError("UNAUTHORIZED", "Authentication failed")
            record = dict(record)
            record.update(
                {
                    "device_id": pending_device_id,
                    "token_hash": pending_hash,
                    "scopes": record.get("pending_scopes", list(TOKEN_SCOPES)),
                    "expires_at": pending_expires,
                    "ttl_seconds": record.get(
                        "pending_ttl_seconds", TOKEN_TTL_SECONDS,
                    ),
                    "url": record.get("pending_url", ""),
                },
            )
            for key in (
                "pending_token_hash",
                "pending_expires_at",
                "pending_scopes",
                "pending_ttl_seconds",
                "pending_url",
                "pending_device_id",
            ):
                record.pop(key, None)
        record.setdefault("scopes", list(TOKEN_SCOPES))
        record.setdefault("ttl_seconds", TOKEN_TTL_SECONDS)
        expires_at = float(record.get("expires_at", 0))
        if expires_at <= now:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        ttl = int(record.get("ttl_seconds", TOKEN_TTL_SECONDS))
        changed = matched_kind == "pending"
        if renew and expires_at - now < min(TOKEN_RENEW_WINDOW, ttl // 2):
            record["expires_at"] = now + ttl
            changed = True
        if changed:
            self._write(record)
        return _record_public(record), verifier_key

    def rotate(
        self,
        device_id: str,
        url: str,
        *,
        scopes: Sequence[str] | None = None,
        ttl: int | None = None,
    ) -> tuple[str, dict[str, Any]]:
        current = self.load()
        effective_scopes = scopes or current.get("scopes") or list(TOKEN_SCOPES)
        effective_ttl = int(ttl or current.get("ttl_seconds") or TOKEN_TTL_SECONDS)
        token, record = self.make_token(
            device_id,
            url,
            scopes=effective_scopes,
            ttl=effective_ttl,
        )
        self.save(
            token,
            device_id,
            url,
            scopes=record["scopes"],
            expires_at=record["expires_at"],
            ttl_seconds=record["ttl_seconds"],
        )
        return token, record

    def revoke(self) -> None:
        self.clear()

    def clear(self) -> None:
        with contextlib.suppress(FileNotFoundError):
            self.path.unlink()


class AuthLimiter:
    """Global failed-handshake limiter with a temporary lockout."""

    def __init__(
        self,
        *,
        max_failures: int = 5,
        window_seconds: float = 60.0,
        lockout_seconds: float = 300.0,
    ) -> None:
        self.max_failures = max_failures
        self.window_seconds = window_seconds
        self.lockout_seconds = lockout_seconds
        self._failures: dict[str, deque[float]] = defaultdict(deque)
        self._locked_until: dict[str, float] = {}

    def is_locked(self, key: str) -> bool:
        now = time.monotonic()
        until = self._locked_until.get(key, 0.0)
        if until <= now:
            self._locked_until.pop(key, None)
            return False
        return True

    def fail(self, key: str) -> None:
        now = time.monotonic()
        failures = self._failures[key]
        failures.append(now)
        while failures and failures[0] <= now - self.window_seconds:
            failures.popleft()
        if len(failures) >= self.max_failures:
            self._locked_until[key] = now + self.lockout_seconds
            failures.clear()

    def success(self, key: str) -> None:
        self._failures.pop(key, None)
        self._locked_until.pop(key, None)


class DeviceSession:
    """A live JSON-RPC session with one device."""

    def __init__(
        self,
        websocket: ServerConnection,
        store: TokenStore,
        host_url: str,
        event_handler: EventCallback | None = None,
        client_name: str = "lldroid-python",
        client_version: str = "0.1.0",
        scopes: Sequence[str] = TOKEN_SCOPES,
        token_ttl_seconds: int = TOKEN_TTL_SECONDS,
    ) -> None:
        self._ws = websocket
        self._store = store
        self._host_url = host_url
        self._event_handler = event_handler
        self._client_name = client_name
        self._client_version = client_version
        self._scopes = tuple(scopes)
        self._token_ttl_seconds = int(token_ttl_seconds)
        self._next_id = 0
        self._pending: dict[str, asyncio.Future[dict[str, Any]]] = {}
        self._used_ids: deque[str] = deque(maxlen=1000)
        self._used_id_set: set[str] = set()
        self._send_lock = asyncio.Lock()
        self._closed = False
        self._events: asyncio.Queue[Event] = asyncio.Queue()
        self._handler_queue: asyncio.Queue[Event] = asyncio.Queue(maxsize=100)
        self._handler_stop = asyncio.Event()
        self._handler_task: asyncio.Task[None] | None = None
        self._background_tasks: set[asyncio.Task[None]] = set()
        self._closing = False
        self.info: HelloResult | None = None
        self._raw_info: HelloResult | None = None
        self.paired = False
        self.scopes: tuple[str, ...] = ()
        self._hello_started = False
        self._nonce = ""
        self._nonce_expires = 0.0
        if event_handler is not None:
            self._handler_task = asyncio.create_task(self._dispatch_events())
        self._reader_task = asyncio.create_task(self._reader())

    @property
    def closed(self) -> bool:
        return self._closed

    @property
    def capabilities(self) -> tuple[str, ...]:
        return self.info.capabilities if self.info else ()

    async def hello(
        self,
        *,
        pairing_code: str | None = None,
        expected_device_id: str | None = None,
    ) -> HelloResult:
        if self._hello_started:
            raise ConnectorError("BUSY", "Handshake already started")
        self._hello_started = True
        nonce = secrets.token_urlsafe(32)
        self._nonce = nonce
        self._nonce_expires = time.monotonic() + HELLO_TIMEOUT_SECONDS
        params: dict[str, Any] = {
            "protocolVersion": PROTOCOL_VERSION,
            "clientName": self._client_name,
            "clientVersion": self._client_version,
            "nonce": nonce,
        }
        result = await self.request(
            "connector.hello",
            params,
            timeout=HELLO_TIMEOUT_SECONDS,
        )
        if time.monotonic() > self._nonce_expires:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        if not hmac.compare_digest(str(result.get("nonce", "")), nonce):
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        if str(result.get("protocolVersion", "")) != PROTOCOL_VERSION:
            raise ConnectorError("UNSUPPORTED", "Unsupported protocol version")
        device_id = str(result.get("deviceId", "")).strip()
        if not device_id:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        if expected_device_id and not hmac.compare_digest(expected_device_id, device_id):
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        auth = result.get("auth") or {}
        if not isinstance(auth, dict):
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        code_proof = str(auth.get("pairingCodeProof", ""))
        token_proof = str(auth.get("deviceTokenProof", ""))
        hello_msg = _hello_message(nonce, device_id)
        token_value: str | None = None
        record: dict[str, Any] | None = None
        verifier_key = ""
        pairing = bool(
            pairing_code
            and code_proof
            and hmac.compare_digest(
                code_proof, _hmac_hex(pairing_code, hello_msg),
            )
        )
        if pairing:
            token_value, record = self._store.make_token(
                device_id,
                self._host_url,
                scopes=self._scopes,
                ttl=self._token_ttl_seconds,
            )
            verifier_key = str(pairing_code)
        elif token_proof:
            # Renew the expiry before sending it so the device receives the new
            # value; only the TTL changes here, not the token hash.
            record, verifier_key = self._store.verify_proof(
                token_proof, hello_msg, device_id, renew=True,
            )
        if record is None:
            raise ConnectorError("UNAUTHORIZED", "Authentication failed")
        if token_value is not None:
            self._store.save_pending(
                token_value,
                device_id,
                self._host_url,
                scopes=record["scopes"],
                expires_at=float(record["expires_at"]),
                ttl_seconds=int(record["ttl_seconds"]),
            )
        params_out: dict[str, Any] = {
            "deviceId": device_id,
            "expiresAt": record["expiresAt"],
            "scopes": list(record["scopes"]),
            "nonce": nonce,
            "hostProof": _hmac_hex(
                verifier_key,
                _authenticated_message(
                    nonce, device_id, str(record["expiresAt"]), record["scopes"],
                ),
            ),
        }
        if token_value is not None:
            params_out["deviceToken"] = token_value
        ack = await self.request(
            "connector.authenticated",
            params_out,
            timeout=5.0,
        )
        if not bool(ack.get("saved", False)):
            if token_value is not None:
                self._store.clear_pending()
            raise ConnectorError("UNAUTHORIZED", "Device did not confirm the token")
        if token_value is not None:
            self._store.save(
                token_value,
                device_id,
                self._host_url,
                scopes=record["scopes"],
                expires_at=record["expires_at"],
                ttl_seconds=record["ttl_seconds"],
            )
            self.paired = True
        self._raw_info = HelloResult.from_dict(result)
        self.info = self._filter_info(
            self._raw_info,
            tuple(record["scopes"]),
        )
        self.scopes = tuple(str(item) for item in record["scopes"])
        return self.info

    @staticmethod
    def _filter_info(info: HelloResult, scopes: Sequence[str]) -> HelloResult:
        allowed = set(scopes)
        read_caps = {
            "ui.snapshot",
            "screen.capture",
            "device.info",
            "app.current",
            "artifact.read",
        }
        capabilities = []
        for capability in info.capabilities:
            if capability in read_caps and "read" not in allowed:
                continue
            if (
                (capability.startswith("input.") or capability == "app.launch")
                and "input" not in allowed
            ):
                continue
            if capability == "shell.exec" and "shell" not in allowed:
                continue
            capabilities.append(capability)
        permissions = []
        for permission in info.permissions:
            if permission == "accessibility.read" and "read" not in allowed:
                continue
            if permission == "accessibility.actions" and "input" not in allowed:
                continue
            if permission == "shell.exec" and "shell" not in allowed:
                continue
            permissions.append(permission)
        return HelloResult(
            protocol_version=info.protocol_version,
            device_id=info.device_id,
            device_name=info.device_name,
            capabilities=tuple(capabilities),
            permissions=tuple(permissions),
            limits=info.limits,
        )

    def update_info_scopes(self, scopes: Sequence[str]) -> None:
        if self._raw_info is None:
            return
        self.info = self._filter_info(self._raw_info, scopes)
        self.scopes = tuple(scopes)

    async def send_notification(self, method: str, params: dict[str, Any]) -> None:
        await self._ws.send(
            json.dumps({"jsonrpc": "2.0", "method": method, "params": params}),
        )

    async def request(
        self,
        method: str,
        params: dict[str, Any] | None = None,
        *,
        timeout: float = 60.0,
        request_id: str | None = None,
    ) -> dict[str, Any]:
        if self._closed:
            raise ConnectorError(
                "CONNECTION_CLOSED",
                "Device connection is closed",
                retryable=True,
            )
        async with self._send_lock:
            if request_id is None:
                self._next_id += 1
                request_id = f"l-{self._next_id}"
            else:
                request_id = str(request_id)
                if request_id in self._pending:
                    raise ValueError(f"Request id is already pending: {request_id}")
                if request_id in self._used_id_set:
                    raise ValueError(f"Request id was already used: {request_id}")
                if request_id.startswith("l-") and request_id[2:].isdigit():
                    self._next_id = max(self._next_id, int(request_id[2:]))
            self._remember_request_id(request_id)
            loop = asyncio.get_running_loop()
            future: asyncio.Future[dict[str, Any]] = loop.create_future()
            self._pending[request_id] = future
            payload = {
                "jsonrpc": "2.0",
                "id": request_id,
                "method": method,
                "params": params or {},
            }
            try:
                await self._ws.send(json.dumps(payload))
            except ConnectionClosed as exc:
                self._pending.pop(request_id, None)
                raise ConnectorError(
                    "CONNECTION_CLOSED",
                    "Failed to send request",
                    retryable=True,
                ) from exc
        try:
            return await asyncio.wait_for(future, timeout)
        except asyncio.CancelledError:
            if method not in {"connector.hello", "connector.authenticated", "connector.cancel"}:
                self._spawn_background(self._cancel_remote(request_id))
            raise
        except TimeoutError as exc:
            if method not in {"connector.hello", "connector.authenticated", "connector.cancel"}:
                await self._cancel_remote(request_id)
            raise ConnectorError(
                "TIMEOUT",
                f"{method} timed out after {timeout}s",
                retryable=True,
            ) from exc
        finally:
            self._pending.pop(request_id, None)

    def _remember_request_id(self, request_id: str) -> None:
        if len(self._used_ids) >= 1000:
            old = self._used_ids.popleft()
            self._used_id_set.discard(old)
        self._used_ids.append(request_id)
        self._used_id_set.add(request_id)

    def _spawn_background(self, coro: Coroutine[Any, Any, None]) -> None:
        task: asyncio.Task[None] = asyncio.create_task(coro)
        self._background_tasks.add(task)
        task.add_done_callback(self._background_tasks.discard)

    async def _cancel_remote(self, request_id: str) -> None:
        """Best-effort cancel of a timed-out command; do not wait for a reply."""
        with contextlib.suppress(Exception):
            await self._ws.send(
                json.dumps(
                    {
                        "jsonrpc": "2.0",
                        "method": "connector.cancel",
                        "params": {"requestId": request_id},
                    },
                ),
            )

    async def _dispatch_events(self) -> None:
        handler = self._event_handler
        if handler is None:
            return
        while not self._handler_stop.is_set():
            try:
                event = await asyncio.wait_for(self._handler_queue.get(), timeout=0.5)
            except TimeoutError:
                continue
            try:
                result = handler(event)
                if asyncio.iscoroutine(result):
                    await result
            except asyncio.CancelledError:
                raise
            except Exception:
                pass
            finally:
                self._handler_queue.task_done()

    async def _reader(self) -> None:
        try:
            async for raw in self._ws:
                try:
                    message = json.loads(raw)
                except ValueError:
                    continue
                if not isinstance(message, dict):
                    continue
                try:
                    await self._handle_frame(message)
                except Exception:
                    # One malformed frame must never kill the reader for the
                    # whole live session.
                    continue
        except ConnectionClosed:
            pass
        finally:
            self._closed = True
            self._fail_pending()
            self._handler_stop.set()

    async def _handle_frame(self, message: dict[str, Any]) -> None:
        request_id = message.get("id")
        key = str(request_id) if request_id is not None else None
        if key is not None and key in self._pending:
            future = self._pending[key]
            if future.done():
                return
            if "error" in message:
                future.set_exception(self._parse_error(message["error"]))
                return
            result = message.get("result")
            if result is None:
                result = {}
            if not isinstance(result, dict):
                future.set_exception(
                    ConnectorError("INTERNAL", "Malformed response"),
                )
                return
            future.set_result(dict(result))
            return
        if message.get("method"):
            params = message.get("params")
            if params is not None and not isinstance(params, dict):
                return
            event = Event.from_dict(message)
            await self._events.put(event)
            if self._handler_task is not None:
                # A slow handler must not block the reader; overflow is
                # dropped for the handler but remains in next_event.
                with contextlib.suppress(asyncio.QueueFull):
                    self._handler_queue.put_nowait(event)

    def _fail_pending(self) -> None:
        error = ConnectorError(
            "CONNECTION_CLOSED",
            "Device connection is closed",
            retryable=True,
        )
        for future in self._pending.values():
            if not future.done():
                future.set_exception(error)
        self._pending.clear()

    @staticmethod
    def _parse_error(error: Any) -> ConnectorError:
        if not isinstance(error, dict):
            return ConnectorError("INTERNAL", "Malformed error")
        raw_data = error.get("data")
        data: dict[str, Any] = raw_data if isinstance(raw_data, dict) else {}
        raw_rpc_code = error.get("code", -32603)
        try:
            rpc_code = int(raw_rpc_code)
        except (TypeError, ValueError):
            rpc_code = -32603
        default_codes = {
            -32700: "PARSE_ERROR",
            -32600: "INVALID_REQUEST",
            -32601: "METHOD_NOT_FOUND",
            -32602: "INVALID_PARAMS",
            -32603: "INTERNAL",
        }
        code = str(data.get("code") or default_codes.get(rpc_code, "INTERNAL"))
        message = str(error.get("message") or "Unknown error")
        raw_details = data.get("details")
        details = raw_details if isinstance(raw_details, dict) else {}
        return ConnectorError(
            code,
            message,
            rpc_code=rpc_code,
            retryable=bool(data.get("retryable", False)),
            details=details,
        )

    async def next_event(self, timeout: float | None = None) -> Event:
        if timeout is None:
            return await self._events.get()
        return await asyncio.wait_for(self._events.get(), timeout)

    async def cancel(self, request_id: str) -> bool:
        """Cancel an in-flight command by its JSON-RPC id."""
        result = await self.request(
            "connector.cancel",
            {"requestId": str(request_id)},
            timeout=5.0,
        )
        return bool(result.get("cancelled", False))

    async def ping(self) -> dict[str, Any]:
        return await self.request("connector.ping")

    async def get_capabilities(self) -> dict[str, Any]:
        return await self.request("connector.getCapabilities")

    async def device_info(self) -> DeviceInfo:
        return DeviceInfo.from_dict(await self.request("device.info"))

    async def accessibility_status(self) -> dict[str, Any]:
        return await self.request("accessibility.status")

    async def ui_snapshot(
        self,
        *,
        include_invisible: bool = False,
        max_nodes: int = 200,
        focused_package: str | None = None,
    ) -> UiSnapshot:
        params: dict[str, Any] = {
            "includeInvisible": include_invisible,
            "maxNodes": max_nodes,
        }
        if focused_package:
            params["focusedPackage"] = focused_package
        return UiSnapshot.from_dict(await self.request("ui.snapshot", params))

    async def screen_capture(self, *, inline: bool = False) -> Artifact:
        try:
            result = await self.request("screen.capture", {"inline": inline})
        except ConnectorError as exc:
            if inline and exc.code == "ARTIFACT_TOO_LARGE":
                result = await self.request("screen.capture", {"inline": False})
            else:
                raise
        artifact_id = str(result.get("artifactId", ""))
        expected_size = int(result.get("sizeBytes", 0))
        expected_sha256 = str(result.get("sha256", ""))
        inline_data = result.get("dataBase64")
        if inline and inline_data:
            data = base64.b64decode(str(inline_data))
            if expected_size and len(data) != expected_size:
                raise ConnectorError(
                    "ARTIFACT_CORRUPTED",
                    f"Expected {expected_size} bytes, got {len(data)}",
                )
            if expected_sha256 and hashlib.sha256(data).hexdigest() != expected_sha256:
                raise ConnectorError("ARTIFACT_CORRUPTED", "SHA-256 mismatch")
        else:
            data = await self.artifact_bytes(
                artifact_id,
                expected_size=expected_size,
                expected_sha256=expected_sha256,
            )
        return Artifact(
            artifact_id=artifact_id,
            mime_type=str(result.get("mimeType", "image/png")),
            size_bytes=int(result.get("sizeBytes", len(data))),
            sha256=str(result.get("sha256", "")),
            captured_at=str(result.get("capturedAt", "")),
            foreground_package=str(result.get("foregroundPackage", "")),
            data=data,
        )

    async def artifact_bytes(
        self,
        artifact_id: str,
        *,
        expected_size: int = 0,
        expected_sha256: str = "",
        max_bytes: int = MAX_ARTIFACT_BYTES,
    ) -> bytes:
        chunks: list[bytes] = []
        offset = 0
        total = 0
        while True:
            result = await self.request(
                "artifact.read",
                {
                    "id": artifact_id,
                    "offset": offset,
                    "limit": ARTIFACT_CHUNK,
                },
            )
            if str(result.get("id", "")) != artifact_id:
                raise ConnectorError("ARTIFACT_CORRUPTED", "Artifact id mismatch")
            if int(result.get("offset", -1)) != offset:
                raise ConnectorError("ARTIFACT_CORRUPTED", "Artifact offset mismatch")
            chunk = base64.b64decode(str(result.get("dataBase64", "")))
            chunks.append(chunk)
            total += len(chunk)
            if total > max_bytes:
                raise ConnectorError(
                    "ARTIFACT_TOO_LARGE",
                    "Artifact exceeds the client limit",
                )
            eof = bool(result.get("eof", True))
            next_offset = int(result.get("nextOffset", offset + len(chunk)))
            if next_offset != offset + len(chunk):
                raise ConnectorError(
                    "ARTIFACT_CORRUPTED",
                    "Artifact nextOffset does not match the chunk size",
                )
            if not eof and not chunk:
                raise ConnectorError(
                    "ARTIFACT_CORRUPTED",
                    "Artifact chunk is empty before eof",
                )
            if eof:
                break
            if next_offset <= offset:
                raise ConnectorError(
                    "ARTIFACT_CORRUPTED",
                    "Artifact nextOffset did not advance",
                )
            offset = next_offset
        data = b"".join(chunks)
        if expected_size and len(data) != expected_size:
            raise ConnectorError(
                "ARTIFACT_CORRUPTED",
                f"Expected {expected_size} bytes, got {len(data)}",
            )
        if expected_sha256:
            digest = hashlib.sha256(data).hexdigest()
            if digest != expected_sha256:
                raise ConnectorError(
                    "ARTIFACT_CORRUPTED",
                    "SHA-256 mismatch",
                )
        return data

    async def tap(self, snapshot_id: int, x: int, y: int) -> bool:
        result = await self.request(
            "input.tap",
            {"snapshotId": snapshot_id, "x": x, "y": y},
        )
        return bool(result.get("ok", False))

    async def long_press(
        self,
        snapshot_id: int,
        x: int,
        y: int,
        duration_ms: int = 700,
    ) -> bool:
        result = await self.request(
            "input.longPress",
            {
                "snapshotId": snapshot_id,
                "x": x,
                "y": y,
                "durationMs": duration_ms,
            },
        )
        return bool(result.get("ok", False))

    async def swipe(
        self,
        snapshot_id: int,
        from_x: int,
        from_y: int,
        to_x: int,
        to_y: int,
        duration_ms: int = 300,
    ) -> bool:
        result = await self.request(
            "input.swipe",
            {
                "snapshotId": snapshot_id,
                "fromX": from_x,
                "fromY": from_y,
                "toX": to_x,
                "toY": to_y,
                "durationMs": duration_ms,
            },
        )
        return bool(result.get("ok", False))

    async def input_text(
        self,
        snapshot_id: int,
        text: str,
        *,
        sensitive: bool = False,
    ) -> bool:
        result = await self.request(
            "input.text",
            {
                "snapshotId": snapshot_id,
                "text": text,
                "sensitive": sensitive,
            },
        )
        return bool(result.get("ok", False))

    async def press_key(self, snapshot_id: int, key: str) -> bool:
        result = await self.request(
            "input.key",
            {"snapshotId": snapshot_id, "key": key},
        )
        return bool(result.get("ok", False))

    async def launch_app(self, snapshot_id: int, package: str) -> bool:
        result = await self.request(
            "app.launch",
            {"snapshotId": snapshot_id, "package": package},
        )
        return bool(result.get("ok", False))

    async def current_app(self) -> dict[str, Any]:
        return await self.request("app.current")

    async def shell_exec(
        self,
        snapshot_id: int,
        command: str,
        *,
        timeout_ms: int = 15000,
        reason: str = "",
    ) -> ShellResult:
        result = await self.request(
            "shell.exec",
            {
                "snapshotId": snapshot_id,
                "command": command,
                "timeoutMs": timeout_ms,
                "reason": reason,
            },
            timeout=max(60.0, timeout_ms / 1000 + 30.0),
        )
        return ShellResult.from_dict(result)

    async def stop(self) -> None:
        try:
            await self.request("connector.stop", {}, timeout=5)
        finally:
            await self.close()

    async def close(self) -> None:
        self._closing = True
        if not self._closed:
            with contextlib.suppress(Exception):
                await self._ws.close()
        self._closed = True
        self._fail_pending()
        with contextlib.suppress(asyncio.CancelledError, Exception):
            await self._reader_task
        self._handler_stop.set()
        handler = self._handler_task
        current = asyncio.current_task()
        if handler is not None and handler is not current:
            handler.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await handler
        for task in list(self._background_tasks):
            task.cancel()

    async def wait_closed(self) -> None:
        handler = self._handler_task
        current = asyncio.current_task()
        if handler is not None and handler is current:
            self._handler_stop.set()
            return
        with contextlib.suppress(asyncio.CancelledError, Exception):
            await self._reader_task
        self._handler_stop.set()
        if handler is not None and not self._closing:
            handler.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await handler


def _is_loopback(host: str) -> bool:
    return host in {"127.0.0.1", "::1", "localhost"} or host.startswith("127.")


class ConnectorHost:
    """WebSocket server that accepts one LLDroid device and exposes a session."""

    def __init__(
        self,
        *,
        host: str = "127.0.0.1",
        port: int = 8765,
        token_file: str | Path | None = None,
        pairing_code: str | None = None,
        ssl_context: Any | None = None,
        event_handler: EventCallback | None = None,
        client_name: str = "lldroid-python",
        client_version: str = "0.1.0",
        allowed_origins: Sequence[str] | None = None,
        scopes: Sequence[str] | None = None,
        token_ttl_seconds: int = TOKEN_TTL_SECONDS,
    ) -> None:
        self.host = host
        self.port = port
        self.token_store = TokenStore(token_file)
        self.pairing_code = pairing_code
        self.ssl_context = ssl_context
        self.event_handler = event_handler
        self.client_name = client_name
        self.client_version = client_version
        self.scopes = tuple(scopes or TOKEN_SCOPES)
        self.token_ttl_seconds = int(token_ttl_seconds)
        self.allowed_origins = list(
            allowed_origins
            if allowed_origins is not None
            else (
                "http://localhost",
                "http://127.0.0.1",
                "https://localhost",
                "https://127.0.0.1",
            )
        )
        self._server: Server | None = None
        self._sessions: asyncio.Queue[DeviceSession] = asyncio.Queue()
        self._active: DeviceSession | None = None
        self._handshake_lock = asyncio.Lock()
        self._auth_limiter = AuthLimiter()
        self._pairing_code_expires = (
            time.monotonic() + PAIRING_CODE_TTL_SECONDS if pairing_code else 0.0
        )

    @property
    def active_session(self) -> DeviceSession | None:
        return self._active

    @property
    def url(self) -> str:
        scheme = "wss" if self.ssl_context else "ws"
        return f"{scheme}://{self.host}:{self.port}"

    async def start(self) -> None:
        if self.ssl_context is None and not _is_loopback(self.host):
            raise ValueError("TLS is required when the connector host is not loopback")
        self._server = await ws_serve(
            self._handle,
            self.host,
            self.port,
            ssl=self.ssl_context,
            max_size=MAX_FRAME_BYTES,
        )
        if self.port == 0 and self._server.sockets:
            self.port = int(self._server.sockets[0].getsockname()[1])

    async def stop(self) -> None:
        if self._active is not None:
            await self._active.close()
            self._active = None
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def __aenter__(self) -> ConnectorHost:
        await self.start()
        return self

    async def __aexit__(self, *args: Any) -> None:
        await self.stop()

    async def wait_for_device(self, timeout: float = 120.0) -> DeviceSession:
        return await asyncio.wait_for(self._sessions.get(), timeout)

    async def revoke_token(self) -> None:
        """Revoke the stored token and drop the active session."""
        self.token_store.revoke()
        self.pairing_code = None
        self._pairing_code_expires = 0.0
        active = self._active
        if active is not None:
            await active.close()
            self._active = None

    async def rotate_token(self, scopes: Sequence[str] | None = None) -> str:
        """Rotate the active device token after the device confirms storage."""
        active = self._active
        if active is None or active.info is None:
            raise ConnectorError("BUSY", "No active device to rotate the token for")
        effective_scopes = tuple(scopes or active.scopes or self.scopes)
        old_key = self.token_store.current_key()
        token, record = self.token_store.make_token(
            active.info.device_id,
            self.url,
            scopes=effective_scopes,
            ttl=self.token_ttl_seconds,
        )
        nonce = secrets.token_urlsafe(32)
        # Persist as pending before the device stores it: if the ACK is lost,
        # the device presents the new token on reconnection and verify() promotes it.
        self.token_store.save_pending(
            token,
            active.info.device_id,
            self.url,
            scopes=record["scopes"],
            expires_at=float(record["expires_at"]),
            ttl_seconds=int(record["ttl_seconds"]),
        )
        ack = await active.request(
            "connector.authenticated",
            {
                "deviceId": active.info.device_id,
                "deviceToken": token,
                "expiresAt": record["expiresAt"],
                "scopes": list(record["scopes"]),
                "nonce": nonce,
                "hostProof": _hmac_hex(
                    old_key,
                    _authenticated_message(
                        nonce,
                        active.info.device_id,
                        str(record["expiresAt"]),
                        record["scopes"],
                    ),
                ),
            },
            timeout=5.0,
        )
        if not bool(ack.get("saved", False)):
            self.token_store.clear_pending()
            raise ConnectorError("UNAUTHORIZED", "Device did not confirm the token")
        self.token_store.save(
            token,
            active.info.device_id,
            self.url,
            scopes=record["scopes"],
            expires_at=record["expires_at"],
            ttl_seconds=record["ttl_seconds"],
        )
        active.update_info_scopes(tuple(str(item) for item in record["scopes"]))
        return str(record["expiresAt"])

    async def _handle(self, websocket: ServerConnection) -> None:
        request = getattr(websocket, "request", None)
        origin = request.headers.get("Origin") if request is not None else None
        if origin is not None and origin not in self.allowed_origins:
            await websocket.close(4003, "origin not allowed")
            return
        remote = websocket.remote_address[0] if websocket.remote_address else "unknown"
        if self._auth_limiter.is_locked(remote):
            await websocket.close(4003, "unauthorized")
            return
        if self._active is not None and not self._active.closed:
            await websocket.close(4009, "busy")
            return
        if self._handshake_lock.locked():
            await websocket.close(4009, "busy")
            return
        async with self._handshake_lock:
            if self._active is not None and not self._active.closed:
                await websocket.close(4009, "busy")
                return
            session = DeviceSession(
                websocket,
                self.token_store,
                self.url,
                self.event_handler,
                client_name=self.client_name,
                client_version=self.client_version,
                scopes=self.scopes,
                token_ttl_seconds=self.token_ttl_seconds,
            )
            stored = self.token_store.load()
            pairing_code = self.pairing_code
            if pairing_code and time.monotonic() > self._pairing_code_expires:
                pairing_code = None
                self.pairing_code = None
            try:
                if pairing_code:
                    await session.hello(pairing_code=pairing_code)
                elif stored.get("token_hash"):
                    await session.hello(
                        expected_device_id=str(stored.get("device_id", "")),
                    )
                else:
                    raise PairingRequiredError(
                        "No stored token: pass a pairing code from the device settings",
                    )
            except (ConnectorError, ConnectionClosed, TimeoutError):
                self._auth_limiter.fail(remote)
                await session.close()
                with contextlib.suppress(Exception):
                    await websocket.close(4003, "unauthorized")
                return
            if session.paired:
                # Pairing code is one-time: the token is used from now on.
                self.pairing_code = None
                self._pairing_code_expires = 0.0
            self._auth_limiter.success(remote)
            self._active = session
            await self._sessions.put(session)
        try:
            await session.wait_closed()
        finally:
            if self._active is session:
                self._active = None
