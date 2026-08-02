# ruff: noqa: F821
"""Safety guard — validates and blocks dangerous actions."""

from __future__ import annotations

import json
import logging
import re
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .executor import Action

logger = logging.getLogger(__name__)


class DangerLevel(Enum):
    GREEN = "green"
    YELLOW = "yellow"
    RED = "red"


@dataclass
class GuardResult:
    allowed: bool
    level: DangerLevel
    requires_confirmation: bool = False
    reason: str = ""


DEFAULT_FORBIDDEN_PATTERNS: list[str] = [
    r"rm\s+-rf\s+/",
    r"rm\s+-rf\s+--no-preserve-root",
    r"dd\s+if=",
    r"mkfs\.",
    r":\(\)\s*\{ :\|:& \};:",
    r"chmod\s+777\s+/",
    r"mount\s+-o\s+remount",
    r">\s*/dev/sda",
    r"mkfs\s",
    r"fdisk\s",
    r"parted\s",
]

DEFAULT_FORBIDDEN_COMMANDS: list[str] = [
    "reboot",
    "poweroff",
    "halt",
    "shutdown",
    "pm uninstall",
    "settings put secure",
    "settings put global",
    "rm -rf /sdcard",
    "rm -rf /data",
    "rm -rf /system",
]

READ_ONLY_SHELL_PATTERNS: list[str] = [
    r"^ls\b", r"^cat\b", r"^ps\b", r"^df\b", r"^du\b",
    r"^grep\b", r"^find\b", r"^head\b", r"^tail\b", r"^wc\b",
    r"^stat\b", r"^file\b", r"^which\b", r"^whoami\b",
    r"^date\b", r"^uptime\b", r"^uname\b", r"^pwd\b",
    r"^id\b", r"^env\b", r"^printenv\b", r"^dumpsys\b",
    r"^logcat\b", r"^pm list\b", r"^pm path\b",
    r"^cmd package list\b", r"^settings get\b", r"^settings list\b",
]


class Guard:
    def __init__(self, safety_mode: str = "strict") -> None:
        self._safety_mode = safety_mode
        self._forbidden_patterns: list[str] = list(DEFAULT_FORBIDDEN_PATTERNS)
        self._forbidden_commands: list[str] = list(DEFAULT_FORBIDDEN_COMMANDS)
        self._custom_rules: list[tuple[str, DangerLevel]] = []

    def check(self, action: Action) -> GuardResult:
        level = self._classify(action)

        if level in (DangerLevel.GREEN, DangerLevel.YELLOW):
            return GuardResult(allowed=True, level=level)
        elif level == DangerLevel.RED:
            if self._safety_mode == "permissive":
                logger.warning("RED action allowed (permissive mode): %s", action.action)
                return GuardResult(allowed=True, level=level)
            elif self._safety_mode == "normal":
                reason = f"RED action blocked: {action.action} params={action.params}"
                logger.warning(reason)
                return GuardResult(
                    allowed=False,
                    level=level,
                    requires_confirmation=True,
                    reason=reason,
                )
            else:
                reason = f"RED action requires confirmation: {action.action} params={action.params}"
                return GuardResult(
                    allowed=False,
                    level=level,
                    requires_confirmation=True,
                    reason=reason,
                )
        return GuardResult(allowed=True, level=DangerLevel.GREEN)

    def request_user_confirmation(self, action: Action) -> bool:
        params_str = json.dumps(action.params, ensure_ascii=False)
        prompt = (
            f"\n[LLDroid Guard] Action requires confirmation:\n"
            f"  Action: {action.action}\n"
            f"  Params: {params_str}\n"
            f"  Allow? [y/N]: "
        )
        try:
            response = input(prompt).strip().lower()
            return response in ("y", "yes", "да")
        except (EOFError, KeyboardInterrupt):
            return False

    def add_custom_rule(self, pattern: str, level: DangerLevel) -> None:
        self._custom_rules.append((pattern, level))

    def load_rules_file(self, path: str) -> None:
        rules_path = Path(path)
        if not rules_path.exists():
            return
        try:
            data = json.loads(rules_path.read_text(encoding="utf-8"))
            if isinstance(data, list):
                for entry in data:
                    if isinstance(entry, dict):
                        pattern = entry.get("pattern", "")
                        level_str = entry.get("level", "yellow")
                        try:
                            level = DangerLevel(level_str.lower())
                        except ValueError:
                            level = DangerLevel.YELLOW
                        self.add_custom_rule(pattern, level)
            logger.info("Loaded %d custom safety rules from %s", len(data), path)
        except (json.JSONDecodeError, OSError) as e:
            logger.warning("Failed to load safety rules from %s: %s", path, e)

    def _classify(self, action: Action) -> DangerLevel:
        action_type = action.action

        if action_type in ("tap", "swipe", "long_press", "input_text",
                           "wait", "screenshot", "done", "fail"):
            return DangerLevel.GREEN

        if action_type == "shell":
            return self._classify_shell(action)

        if action_type in ("press_key", "launch_app"):
            return DangerLevel.YELLOW

        return DangerLevel.RED

    def _classify_shell(self, action: Action) -> DangerLevel:
        command = str(action.params.get("command", ""))
        if not command:
            return DangerLevel.GREEN

        for rule_pattern, rule_level in self._custom_rules:
            if re.search(rule_pattern, command):
                return rule_level

        for pattern in self._forbidden_patterns:
            if re.search(pattern, command):
                return DangerLevel.RED

        for forbidden in self._forbidden_commands:
            if forbidden in command:
                return DangerLevel.RED

        for pattern in READ_ONLY_SHELL_PATTERNS:
            if re.match(pattern, command.strip()):
                return DangerLevel.YELLOW

        return DangerLevel.RED
