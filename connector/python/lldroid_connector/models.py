"""Typed models for the LLDroid Agent Connector Protocol (LACP 0.1)."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any


class ConnectorError(Exception):
    """JSON-RPC error returned by the device."""

    def __init__(
        self,
        code: str,
        message: str,
        *,
        rpc_code: int = -32603,
        retryable: bool = False,
        details: dict[str, Any] | None = None,
    ) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.rpc_code = rpc_code
        self.retryable = retryable
        self.details = details or {}

    def __str__(self) -> str:
        suffix = f" (retryable={self.retryable})" if self.retryable else ""
        return f"{self.code}: {self.message}{suffix}"


class PairingRequiredError(ConnectorError):
    def __init__(self, message: str = "Device pairing is required") -> None:
        super().__init__("PAIRING_REQUIRED", message, retryable=True)


@dataclass(frozen=True)
class Bounds:
    left: int
    top: int
    right: int
    bottom: int

    @property
    def center(self) -> tuple[int, int]:
        return ((self.left + self.right) // 2, (self.top + self.bottom) // 2)

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> Bounds:
        return cls(
            left=int(data.get("left", 0)),
            top=int(data.get("top", 0)),
            right=int(data.get("right", 0)),
            bottom=int(data.get("bottom", 0)),
        )


@dataclass(frozen=True)
class UiNode:
    node_id: str
    parent_id: str | None
    class_name: str
    package_name: str
    text: str
    content_description: str
    hint_text: str
    bounds: Bounds
    clickable: bool
    editable: bool
    focused: bool
    enabled: bool
    visible: bool
    protected: bool
    depth: int

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> UiNode:
        return cls(
            node_id=str(data.get("nodeId", "")),
            parent_id=data.get("parentId"),
            class_name=str(data.get("className", "")),
            package_name=str(data.get("packageName", "")),
            text=str(data.get("text", "")),
            content_description=str(data.get("contentDescription", "")),
            hint_text=str(data.get("hintText", "")),
            bounds=Bounds.from_dict(data.get("bounds") or {}),
            clickable=bool(data.get("clickable", False)),
            editable=bool(data.get("editable", False)),
            focused=bool(data.get("focused", False)),
            enabled=bool(data.get("enabled", False)),
            visible=bool(data.get("visible", False)),
            protected=bool(data.get("protected", False)),
            depth=int(data.get("depth", 0)),
        )


@dataclass(frozen=True)
class UiSnapshot:
    snapshot_id: int
    captured_at: str
    foreground_package: str
    screen: dict[str, Any]
    nodes: tuple[UiNode, ...]
    tree_hash: str
    truncated: bool

    def node(self, node_id: str) -> UiNode:
        for node in self.nodes:
            if node.node_id == node_id:
                return node
        raise KeyError(node_id)

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> UiSnapshot:
        return cls(
            snapshot_id=int(data.get("snapshotId", 0)),
            captured_at=str(data.get("capturedAt", "")),
            foreground_package=str(data.get("foregroundPackage", "")),
            screen=dict(data.get("screen") or {}),
            nodes=tuple(UiNode.from_dict(item) for item in data.get("nodes") or []),
            tree_hash=str(data.get("treeHash", "")),
            truncated=bool(data.get("truncated", False)),
        )


@dataclass(frozen=True)
class HelloResult:
    protocol_version: str
    device_id: str
    device_name: str
    capabilities: tuple[str, ...]
    permissions: tuple[str, ...]
    limits: dict[str, Any]
    device_token: str | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> HelloResult:
        return cls(
            protocol_version=str(data.get("protocolVersion", "")),
            device_id=str(data.get("deviceId", "")),
            device_name=str(data.get("deviceName", "")),
            capabilities=tuple(str(item) for item in data.get("capabilities") or []),
            permissions=tuple(str(item) for item in data.get("permissions") or []),
            limits=dict(data.get("limits") or {}),
            device_token=data.get("deviceToken"),
        )


@dataclass(frozen=True)
class DeviceInfo:
    manufacturer: str
    model: str
    android_version: str
    sdk_int: int
    screen_width: int
    screen_height: int
    density_dpi: int
    locked: bool
    device_name: str
    app_version: str

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> DeviceInfo:
        return cls(
            manufacturer=str(data.get("manufacturer", "")),
            model=str(data.get("model", "")),
            android_version=str(data.get("androidVersion", "")),
            sdk_int=int(data.get("sdkInt", 0)),
            screen_width=int(data.get("screenWidth", 0)),
            screen_height=int(data.get("screenHeight", 0)),
            density_dpi=int(data.get("densityDpi", 0)),
            locked=bool(data.get("locked", False)),
            device_name=str(data.get("deviceName", "")),
            app_version=str(data.get("appVersion", "")),
        )


@dataclass(frozen=True)
class Artifact:
    artifact_id: str
    mime_type: str
    size_bytes: int
    sha256: str
    captured_at: str
    foreground_package: str
    data: bytes | None = field(default=None, repr=False)


@dataclass(frozen=True)
class ShellResult:
    stdout: str
    stderr: str
    exit_code: int
    stdout_truncated: bool
    stderr_truncated: bool

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> ShellResult:
        return cls(
            stdout=str(data.get("stdout", "")),
            stderr=str(data.get("stderr", "")),
            exit_code=int(data.get("exitCode", 0)),
            stdout_truncated=bool(data.get("stdoutTruncated", False)),
            stderr_truncated=bool(data.get("stderrTruncated", False)),
        )


@dataclass(frozen=True)
class Event:
    method: str
    params: dict[str, Any]

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> Event:
        return cls(
            method=str(data.get("method", "")),
            params=dict(data.get("params") or {}),
        )
