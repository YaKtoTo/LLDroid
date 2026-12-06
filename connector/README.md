# LLDroid Connector

Reference host adapter for the **LLDroid Agent Connector Protocol (LACP) 0.1**.

The Android app opens an outgoing WebSocket to this host. The host sends a
one-time nonce; the device proves a pairing code or its host-issued token; only
then does the host issue a scoped token and expose typed commands. Secrets are
never sent by the host. The device remains the executor: the host does not plan,
does not call an LLM and does not need an LLM key.

```text
External agent
     |
     | Python SDK / CLI
     v
ConnectorHost (this package)  <--- outgoing WSS ---  LLDroid Android app
     |                                                   |
     +--- ui.snapshot / screen.capture                   +--- AccessibilityService
     +--- input.* / app.*                                +--- ActionExecutor
     +--- shell.exec (opt-in)                            +--- audited local policy
```

## Requirements

- Python 3.11+
- `websockets>=13`
- LLDroid with the challenge-response handshake (0.5.3+) and the connector enabled

## Install

```bash
cd connector/python
python -m venv .venv
.venv/Scripts/activate            # Windows
# source .venv/bin/activate       # Linux / macOS
pip install -e .
```

For tests:

```bash
pip install -e ".[dev]"
pytest tests -q
```

## Device setup

1. Open LLDroid → menu → Settings → Connector.
2. Set the host URL:
   - `wss://your-host.example/connector` for a TLS host;
   - `ws://127.0.0.1:8765` for a local debug host over `adb reverse`.
3. Enable **Allow control** for `input.*` and `app.launch`.
4. Enable **Allow shell** only if the external agent needs it.
5. Tap **New code** and start the connector.

## Pair the device

```bash
lldroid-connector pair --port 8765 --pairing-code 123456
```

The device confirms the host-issued token with an ACK; the host stores only its
SHA-256 hash in `~/.lldroid/connector.json` with mode `0600`. Pass `--token-file`
to use another path. Tokens are read-only by default; add
`--scopes read,input,shell` to allow input and shell, and
`--token-ttl-hours 24` to change the TTL. The token can be revoked at any time in
LLDroid settings.

## CLI

```bash
# Print hello, device.info and accessibility status
lldroid-connector probe --port 8765

# Print a structured UI snapshot
lldroid-connector snapshot --max-nodes 80

# PNG screenshot (artifact is downloaded in chunks and checked by SHA-256)
lldroid-connector capture --out screen.png

# Tap after taking a fresh snapshot
lldroid-connector tap --x 540 --y 1200

# Read-only shell allowlist, only if enabled on the device
lldroid-connector shell --command "getprop ro.build.version.release"

# Interactive session
lldroid-connector serve --port 8765
```

Every command starts a short-lived host and waits for the device to reconnect.
Use `serve` for a persistent session.

### Local development over USB

```bash
adb reverse tcp:8765 tcp:8765
lldroid-connector serve --bind 127.0.0.1 --port 8765
```

Set the device host URL to `ws://127.0.0.1:8765`. Cleartext is allowed only
for `localhost`/`127.0.0.1`; everything else must use `wss://`.

## Python API

```python
import asyncio

from lldroid_connector import ConnectorHost


async def main() -> None:
    async with ConnectorHost(port=8765) as host:
        session = await host.wait_for_device(timeout=120)
        snapshot = await session.ui_snapshot(max_nodes=100)
        print(snapshot.foreground_package, len(snapshot.nodes))

        node = next((n for n in snapshot.nodes if n.clickable), None)
        if node is not None:
            x, y = node.bounds.center
            await session.tap(snapshot.snapshot_id, x, y)

        await session.screen_capture()  # PNG bytes + SHA-256
        await session.stop()            # stops the connector on the device


asyncio.run(main())
```

`ConnectorHost` accepts `token_file`, `pairing_code`, `ssl_context`,
`event_handler`, `client_name` and `allowed_origins`. It binds to `127.0.0.1` by
default and refuses to start without TLS outside loopback. `DeviceSession`
exposes typed methods for `ui.snapshot`, `screen.capture`, `input.*`, `app.*`,
`shell.exec`, `artifact.read`, `connector.cancel` and `connector.stop`.
`shell.exec` runs an argv allowlist (no `sh -c`), and every call needs a local
approval. Snapshots live 1500 ms and are invalidated after input/shell; take a
fresh `ui.snapshot` before the next action. `ui.snapshot`, `screen.capture` and
`shell.exec` return `DEVICE_LOCKED` unless allow-while-locked is enabled.

Every request has a JSON-RPC id. To cancel a long-running command, pass an
explicit id and call `cancel`:

```python
task = asyncio.create_task(
    session.request("input.tap", {"snapshotId": 7, "x": 540, "y": 1200},
                    request_id="tap-1"),
)
await session.cancel("tap-1")
```

Per-method schemas live in `connector/protocol/lacp-0.1.methods.json`; examples
in `connector/protocol/examples/`. `pytest connector/python/tests` validates both
against `jsonschema`, including artifact `id`/`offset`/`nextOffset`/`eof` and
`sha256` checks.

## TLS

The host is the TLS server. Pass a certificate and key:

```bash
lldroid-connector serve --port 8765 --certfile cert.pem --keyfile key.pem
```

The Android device verifies the certificate with the system trust store. For a
private CA, install the CA on the device. `ws://` is accepted only for
localhost; the host refuses to bind a non-loopback address without TLS. mTLS and
certificate pinning are a separate follow-up, not part of LACP 0.1 P0.

## Security model

- Pairing codes are six digits, one-time, and expire after five minutes; the host
  verifies the code and `deviceId` before issuing anything.
- Tokens are host-issued with a 24-hour TTL (configurable) and read-only scope by
  default; `input`/`shell` are opt-in via `--scopes`. The device stores the token
  in Android Keystore (AES/GCM); the host stores only its SHA-256 hash with `0600`
  permissions and commits it only after the device ACKs
  `connector.authenticated`.
- The host sends only a nonce before authentication; it never sends the pairing
  code or token. Failed handshakes are rate-limited and close immediately.
- The host binds `127.0.0.1` by default and requires TLS off loopback. Browser
  `Origin` headers are checked against an allowlist.
- `input.*` and `shell.exec` are separate device-side permissions, off by default.
- `shell.exec` and `app.launch` require a local confirmation (notification or
  in-app dialog) with allow-once, allow-for-5-minutes and deny actions.
- `shell.exec` is plain app UID only: no root, no Shizuku, dangerous commands blocked.
- `ui.snapshot` redacts `isPassword` fields and includes a `protected` flag.
- One command runs at a time; parallel commands get `BUSY` and can be cancelled.
- Events are dispatched to a bounded handler queue (100). If the handler is slow,
  new handler notifications are dropped; `next_event()` still receives them.
- Requests are rate-limited; responses are not replayed; a new session gets a fresh cache.
- Every action is written to a local JSON-lines audit log with sensitive parameters redacted.
- Local stop in the notification closes the session immediately.

## Tests

The host adapter is covered by unit and integration tests with a mock device
(52 tests: no-secret first frame, wrong pairing, token poisoning, expiry,
rotation, ACK durability and pending-token grace, read-only scopes, concurrent
handshake, Origin/TLS, CLI redaction, host-issued token round-trip,
event-handler reentrancy, self-close and blocked-handler cancellation,
timeout/cancelled-request cancel, request-id collision and reuse, BUSY, cancel,
stale snapshot, oversized artifact, reconnect, per-method jsonschema, artifact
id/offset/eof/sha strictness):

```bash
pytest connector/python/tests -q
ruff check connector/python
mypy connector/python/lldroid_connector
```

See [`docs/connector/protocol.md`](../docs/connector/protocol.md) for the full
method reference and [`docs/connector/security.md`](../docs/connector/security.md)
for the threat model.
