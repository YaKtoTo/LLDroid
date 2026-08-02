# ruff: noqa: F821
"""Safety guard — validates and blocks dangerous actions."""

from __future__ import annotations

from dataclasses import dataclass
from enum import Enum
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .executor import Action


class DangerLevel(Enum):
    GREEN = "green"
    YELLOW = "yellow"
    RED = "red"


@dataclass
class GuardResult:
    allowed: bool
    level: DangerLevel
    requires_confirmation: bool
    reason: str = ""


class Guard:
    def __init__(self, safety_mode: str = "strict") -> None:
        self._safety_mode = safety_mode
        self._custom_rules: list[tuple[str, DangerLevel]] = []

    def check(self, action: Action) -> GuardResult:
        raise NotImplementedError

    def request_user_confirmation(self, action: Action) -> bool:
        raise NotImplementedError

    def add_custom_rule(self, pattern: str, level: DangerLevel) -> None:
        self._custom_rules.append((pattern, level))
