"""CLI for the LLDroid host adapter: pairing, probing and quick device actions."""

from __future__ import annotations

import argparse
import asyncio
import contextlib
import json
import ssl
import sys
from collections.abc import Awaitable, Callable
from dataclasses import asdict
from pathlib import Path
from typing import Any

from .client import ConnectorHost, DeviceSession, TokenStore
from .models import ConnectorError, UiSnapshot

Command = Callable[[ConnectorHost, DeviceSession], Awaitable[None]]


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="lldroid-connector",
        description="Host adapter for the LLDroid Agent Connector Protocol 0.1",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--bind", default="127.0.0.1", help="Bind address (loopback by default)")
    common.add_argument("--port", type=int, default=8765, help="Bind port")
    common.add_argument("--token-file", default=None, help="Device token file (0600)")
    common.add_argument("--pairing-code", default=None, help="One-time code from LLDroid")
    common.add_argument("--timeout", type=float, default=120.0, help="Wait for device, seconds")
    common.add_argument(
        "--scopes",
        default="read",
        help="Comma-separated token scopes: read,input,shell (default: read)",
    )
    common.add_argument(
        "--token-ttl-hours",
        type=float,
        default=24.0,
        help="Host-issued token TTL in hours (default: 24)",
    )
    common.add_argument("--certfile", default=None, help="TLS certificate for wss://")
    common.add_argument("--keyfile", default=None, help="TLS private key for wss://")

    sub.add_parser("serve", parents=[common], help="Wait for a device and run an interactive shell")
    sub.add_parser("pair", parents=[common], help="Exchange a pairing code for a device token")
    sub.add_parser("probe", parents=[common], help="Print hello, device.info and capabilities")

    p_snapshot = sub.add_parser("snapshot", parents=[common], help="Print a UI snapshot")
    p_snapshot.add_argument("--max-nodes", type=int, default=200)
    p_snapshot.add_argument("--include-invisible", action="store_true")

    p_capture = sub.add_parser("capture", parents=[common], help="Capture a PNG screenshot")
    p_capture.add_argument("--out", default="screenshot.png")
    p_capture.add_argument("--inline", action="store_true")

    p_tap = sub.add_parser("tap", parents=[common], help="Tap at coordinates")
    p_tap.add_argument("--x", type=int, required=True)
    p_tap.add_argument("--y", type=int, required=True)

    p_shell = sub.add_parser("shell", parents=[common], help="Run a plain shell command")
    p_shell.add_argument("--command", required=True)
    p_shell.add_argument("--timeout-ms", type=int, default=15000)

    return parser


def _ssl_context(args: argparse.Namespace) -> ssl.SSLContext | None:
    if bool(args.certfile) != bool(args.keyfile):
        raise SystemExit("Both --certfile and --keyfile are required for TLS")
    if not args.certfile:
        return None
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(args.certfile, args.keyfile)
    return context


def _make_host(args: argparse.Namespace) -> ConnectorHost:
    if not args.pairing_code:
        stored = TokenStore(args.token_file).load()
        if not stored.get("token_hash"):
            raise SystemExit(
                "No device token and no --pairing-code. Open LLDroid → Settings → "
                "Connector, generate a code and pass it with --pairing-code.",
            )
    scopes = [item.strip() for item in str(args.scopes).split(",") if item.strip()]
    unknown = set(scopes) - {"read", "input", "shell"}
    if unknown or not scopes:
        raise SystemExit(f"Unknown scopes: {', '.join(sorted(unknown)) or '(empty)'}")
    if args.token_ttl_hours <= 0:
        raise SystemExit("--token-ttl-hours must be positive")
    return ConnectorHost(
        host=args.bind,
        port=args.port,
        token_file=args.token_file,
        pairing_code=args.pairing_code,
        ssl_context=_ssl_context(args),
        scopes=scopes,
        token_ttl_seconds=int(args.token_ttl_hours * 3600),
    )


async def _with_device(args: argparse.Namespace, action: Command) -> None:
    host = _make_host(args)
    await host.start()
    print(f"Waiting for device on {host.url}", file=sys.stderr)
    if args.pairing_code:
        print("Pairing with the one-time code from the device", file=sys.stderr)
    try:
        session = await host.wait_for_device(args.timeout)
    except TimeoutError:
        await host.stop()
        raise SystemExit("Device did not connect before timeout") from None
    try:
        await action(host, session)
    finally:
        await session.close()
        await host.stop()


def _print_json(data: Any) -> None:
    print(json.dumps(data, ensure_ascii=False, indent=2))


def _snapshot_dict(snapshot: UiSnapshot) -> dict[str, Any]:
    return {
        "snapshotId": snapshot.snapshot_id,
        "capturedAt": snapshot.captured_at,
        "foregroundPackage": snapshot.foreground_package,
        "screen": snapshot.screen,
        "treeHash": snapshot.tree_hash,
        "truncated": snapshot.truncated,
        "nodes": [asdict(node) for node in snapshot.nodes],
    }


def _snapshot_summary(snapshot: UiSnapshot) -> None:
    print(
        f"snapshot={snapshot.snapshot_id} package={snapshot.foreground_package} "
        f"nodes={len(snapshot.nodes)} truncated={snapshot.truncated}",
    )
    for node in snapshot.nodes[:60]:
        bounds = node.bounds
        flags = []
        if node.clickable:
            flags.append("clickable")
        if node.editable:
            flags.append("editable")
        if node.focused:
            flags.append("focused")
        if node.protected:
            flags.append("protected")
        label = node.text or node.content_description or node.hint_text
        print(
            f"  {node.node_id} {node.class_name} \"{label}\" "
            f"({bounds.left},{bounds.top})-({bounds.right},{bounds.bottom}) "
            f"{' '.join(flags)}",
        )
    if len(snapshot.nodes) > 60:
        print(f"  ... {len(snapshot.nodes) - 60} more nodes")


async def _cmd_pair(host: ConnectorHost, session: DeviceSession) -> None:
    _print_json(asdict(session.info) if session.info else {})
    print(f"Token stored in {host.token_store.path}")
    print("Keep this file private; it grants control over the device.")


async def _cmd_probe(host: ConnectorHost, session: DeviceSession) -> None:
    _print_json(
        {
            "hello": asdict(session.info) if session.info else {},
            "device": asdict(await session.device_info()),
            "accessibility": await session.accessibility_status(),
        },
    )


async def _cmd_snapshot(
    host: ConnectorHost,
    session: DeviceSession,
    *,
    max_nodes: int = 200,
    include_invisible: bool = False,
) -> None:
    snapshot = await session.ui_snapshot(
        include_invisible=include_invisible,
        max_nodes=max_nodes,
    )
    _print_json(_snapshot_dict(snapshot))


async def _cmd_capture(host: ConnectorHost, session: DeviceSession, out: str, inline: bool) -> None:
    artifact = await session.screen_capture(inline=inline)
    path = Path(out)
    if artifact.data is not None:
        path.write_bytes(artifact.data)
    _print_json(
        {
            "artifactId": artifact.artifact_id,
            "mimeType": artifact.mime_type,
            "sizeBytes": artifact.size_bytes,
            "sha256": artifact.sha256,
            "capturedAt": artifact.captured_at,
            "foregroundPackage": artifact.foreground_package,
            "savedTo": str(path),
        },
    )


async def _cmd_tap(host: ConnectorHost, session: DeviceSession, x: int, y: int) -> None:
    snapshot = await session.ui_snapshot()
    ok = await session.tap(snapshot.snapshot_id, x, y)
    print(json.dumps({"ok": ok, "snapshotId": snapshot.snapshot_id, "x": x, "y": y}))


async def _cmd_shell(
    host: ConnectorHost,
    session: DeviceSession,
    command: str,
    timeout_ms: int,
) -> None:
    snapshot = await session.ui_snapshot()
    result = await session.shell_exec(
        snapshot.snapshot_id,
        command,
        timeout_ms=timeout_ms,
        reason="cli",
    )
    _print_json(asdict(result))


async def _repl(session: DeviceSession) -> None:
    print("Commands: snapshot, tap X Y, long X Y [ms], swipe X1 Y1 X2 Y2 [ms],")
    print("          text TEXT, key BACK|HOME|ENTER|RECENTS, launch PACKAGE,")
    print("          shell COMMAND, capture [PATH], stop, quit")
    while True:
        try:
            line = (await asyncio.to_thread(input, "lldroid> ")).strip()
        except (EOFError, KeyboardInterrupt):
            print()
            return
        if not line:
            continue
        command, _, rest = line.partition(" ")
        command = command.lower()
        try:
            if command in {"quit", "exit"}:
                return
            if command == "stop":
                await session.stop()
                return
            if command == "snapshot":
                _snapshot_summary(await session.ui_snapshot())
            elif command == "tap":
                parts = rest.split()
                if len(parts) != 2:
                    print("usage: tap X Y")
                    continue
                snapshot = await session.ui_snapshot()
                ok = await session.tap(snapshot.snapshot_id, int(parts[0]), int(parts[1]))
                print(f"ok={ok}")
            elif command == "long":
                parts = rest.split()
                if len(parts) not in {2, 3}:
                    print("usage: long X Y [ms]")
                    continue
                duration = int(parts[2]) if len(parts) == 3 else 700
                snapshot = await session.ui_snapshot()
                ok = await session.long_press(
                    snapshot.snapshot_id,
                    int(parts[0]),
                    int(parts[1]),
                    duration,
                )
                print(f"ok={ok}")
            elif command == "swipe":
                parts = rest.split()
                if len(parts) not in {4, 5}:
                    print("usage: swipe X1 Y1 X2 Y2 [ms]")
                    continue
                duration = int(parts[4]) if len(parts) == 5 else 300
                snapshot = await session.ui_snapshot()
                ok = await session.swipe(
                    snapshot.snapshot_id,
                    int(parts[0]),
                    int(parts[1]),
                    int(parts[2]),
                    int(parts[3]),
                    duration,
                )
                print(f"ok={ok}")
            elif command == "text":
                if not rest:
                    print("usage: text TEXT")
                    continue
                snapshot = await session.ui_snapshot()
                ok = await session.input_text(snapshot.snapshot_id, rest)
                print(f"ok={ok}")
            elif command == "key":
                if not rest:
                    print("usage: key BACK|HOME|ENTER|RECENTS")
                    continue
                snapshot = await session.ui_snapshot()
                print(f"ok={await session.press_key(snapshot.snapshot_id, rest.strip())}")
            elif command == "launch":
                if not rest:
                    print("usage: launch PACKAGE")
                    continue
                snapshot = await session.ui_snapshot()
                print(f"ok={await session.launch_app(snapshot.snapshot_id, rest.strip())}")
            elif command == "shell":
                if not rest:
                    print("usage: shell COMMAND")
                    continue
                snapshot = await session.ui_snapshot()
                result = await session.shell_exec(snapshot.snapshot_id, rest, reason="repl")
                print(f"exit={result.exit_code}")
                if result.stdout:
                    print(result.stdout, end="" if result.stdout.endswith("\n") else "\n")
                if result.stderr:
                    end = "" if result.stderr.endswith("\n") else "\n"
                    print(result.stderr, file=sys.stderr, end=end)
            elif command == "capture":
                path = rest.strip() or "screenshot.png"
                artifact = await session.screen_capture()
                if artifact.data is not None:
                    Path(path).write_bytes(artifact.data)
                print(f"saved {path} ({artifact.size_bytes} bytes, sha256={artifact.sha256})")
            else:
                print("unknown command; try snapshot, tap, text, shell, quit")
        except ConnectorError as exc:
            print(f"error: {exc}", file=sys.stderr)
        except ValueError as exc:
            print(f"invalid arguments: {exc}", file=sys.stderr)


def main(argv: list[str] | None = None) -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            with contextlib.suppress(Exception):
                reconfigure(encoding="utf-8")
    args = _build_parser().parse_args(argv)
    try:
        if args.command == "serve":
            async def action(host: ConnectorHost, session: DeviceSession) -> None:
                _print_json(asdict(session.info) if session.info else {})
                await _repl(session)

            asyncio.run(_with_device(args, action))
        elif args.command == "pair":
            asyncio.run(_with_device(args, _cmd_pair))
        elif args.command == "probe":
            asyncio.run(_with_device(args, _cmd_probe))
        elif args.command == "snapshot":
            async def action(host: ConnectorHost, session: DeviceSession) -> None:
                await _cmd_snapshot(
                    host,
                    session,
                    max_nodes=args.max_nodes,
                    include_invisible=args.include_invisible,
                )

            asyncio.run(_with_device(args, action))
        elif args.command == "capture":
            async def action(host: ConnectorHost, session: DeviceSession) -> None:
                await _cmd_capture(host, session, args.out, args.inline)

            asyncio.run(_with_device(args, action))
        elif args.command == "tap":
            async def action(host: ConnectorHost, session: DeviceSession) -> None:
                await _cmd_tap(host, session, args.x, args.y)

            asyncio.run(_with_device(args, action))
        elif args.command == "shell":
            async def action(host: ConnectorHost, session: DeviceSession) -> None:
                await _cmd_shell(host, session, args.command, args.timeout_ms)

            asyncio.run(_with_device(args, action))
        else:
            raise SystemExit(f"Unknown command: {args.command}")
    except KeyboardInterrupt:
        raise SystemExit(130) from None


if __name__ == "__main__":
    main()
