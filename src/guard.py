"""Safety guard - validates and blocks dangerous actions."""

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


_SEVERITY: dict[DangerLevel, int] = {
    DangerLevel.GREEN: 0,
    DangerLevel.YELLOW: 1,
    DangerLevel.RED: 2,
}


@dataclass
class GuardResult:
    allowed: bool
    level: DangerLevel
    requires_confirmation: bool = False
    reason: str = ""


DEFAULT_FORBIDDEN_PATTERNS: list[str] = [
    r"rm\s+-[^\s]*[rf][^\s]*\s+/",
    r"rm\s+(?:-[^\s]+\s+)*-[^\s]*[rf][^\s]*\s+/",
    r"rm\s+(?:-[^\s]+\s+)*/[^\s;|&]*",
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
    r"\bfind\b.*\s-(?:delete|exec|execdir|ok|okdir)\b",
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

# Any of these makes a command non-read-only (command substitution, redirection).
_NON_READONLY_METACHARS = re.compile(r"\$\(|`|[<>]|&")
_CHAIN_SPLIT = re.compile(r"\s*(?:;|&&|\|\||\||&|\n)\s*")
_DANGEROUS_FIND_FLAGS = re.compile(
    r"\s-(?:delete|exec|execdir|ok|okdir|fprint|fprintf|fls|fprint0)\b"
)
_LOGCAT_WRITE_FLAGS = set("cfrnG")


class Guard:
    def __init__(self, safety_mode: str = "strict") -> None:
        self._safety_mode = safety_mode.strip().lower()
        self._forbidden_patterns: list[str] = list(DEFAULT_FORBIDDEN_PATTERNS)
        self._forbidden_commands: list[str] = list(DEFAULT_FORBIDDEN_COMMANDS)
        self._custom_rules: list[tuple[re.Pattern[str], DangerLevel]] = []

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
        except (EOFError, OSError, KeyboardInterrupt):
            return False

    def add_custom_rule(self, pattern: str, level: DangerLevel) -> None:
        if not isinstance(pattern, str) or not pattern:
            raise ValueError("Custom rule pattern must be a non-empty string")
        try:
            compiled = re.compile(pattern)
        except re.error as e:
            raise ValueError(f"Invalid custom rule regex {pattern!r}: {e}") from e
        self._custom_rules.append((compiled, level))

    def load_rules_file(self, path: str) -> None:
        rules_path = Path(path)
        if not rules_path.exists():
            return
        try:
            data = json.loads(rules_path.read_text(encoding="utf-8"))
            if isinstance(data, list):
                loaded = 0
                for entry in data:
                    if isinstance(entry, dict):
                        pattern = entry.get("pattern", "")
                        level_str = str(entry.get("level", "yellow"))
                        try:
                            level = DangerLevel(level_str.lower())
                        except ValueError:
                            level = DangerLevel.YELLOW
                        try:
                            self.add_custom_rule(str(pattern), level)
                            loaded += 1
                        except (ValueError, re.error) as e:
                            logger.warning("Skipping invalid safety rule %r: %s", pattern, e)
            logger.info("Loaded %d custom safety rules from %s", len(self._custom_rules), path)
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

    def _is_forbidden(self, command: str) -> bool:
        for pattern in self._forbidden_patterns:
            try:
                if re.search(pattern, command):
                    return True
            except re.error:
                logger.warning("Invalid forbidden pattern skipped: %r", pattern)
        lowered = command.lower()
        return any(forbidden in lowered for forbidden in self._forbidden_commands)

    @staticmethod
    def _split_chain(command: str) -> list[str]:
        parts = [part.strip() for part in _CHAIN_SPLIT.split(command) if part.strip()]
        return parts or [command.strip()]

    def _is_read_only_segment(self, segment: str) -> bool:
        if not segment:
            return False
        if _NON_READONLY_METACHARS.search(segment):
            return False
        if _DANGEROUS_FIND_FLAGS.search(segment):
            return False
        if re.match(r"^logcat\b", segment):
            for token in segment.split()[1:]:
                if token.startswith("-") and any(
                    ch in _LOGCAT_WRITE_FLAGS for ch in token[1:]
                ):
                    return False
        return any(re.match(pattern, segment) for pattern in READ_ONLY_SHELL_PATTERNS)

    def _classify_shell(self, action: Action) -> DangerLevel:
        raw_command = action.params.get("command", "")
        if not isinstance(raw_command, str):
            return DangerLevel.RED
        command = raw_command.strip()
        if not command:
            return DangerLevel.GREEN
        # Раскрываем ${IFS}/$IFS до проверки, чтобы нельзя было разбить токены.
        command = re.sub(r"\$\{?IFS\}?", " ", command)

        segments = self._split_chain(command)

        # Forbidden patterns always take precedence over custom rules.
        if self._is_forbidden(command) or any(self._is_forbidden(seg) for seg in segments):
            return DangerLevel.RED

        if command.startswith(("$(", "`")):
            return DangerLevel.RED

        if all(self._is_read_only_segment(seg) for seg in segments):
            level = DangerLevel.YELLOW
        else:
            level = DangerLevel.RED

        # Custom rules may adjust non-forbidden commands; forbidden patterns
        # were checked above and always stay RED.
        for rule_pattern, rule_level in self._custom_rules:
            try:
                if rule_pattern.search(command):
                    return rule_level
            except re.error:
                logger.warning("Invalid custom rule skipped")
                continue
        return level
