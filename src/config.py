"""Agent configuration loaded from environment variables."""

from __future__ import annotations

import os
from dataclasses import dataclass

from dotenv import load_dotenv

LLM_MODELS = ("gemini", "claude", "openai", "deepseek", "nvidia")
SAFETY_MODES = ("strict", "normal", "permissive")
ENVIRONMENTS = ("auto", "mock", "pcadb", "termux", "native")


def _parse_int_env(name: str, default: int, *, minimum: int = 1) -> int:
    raw = os.getenv(name)
    if raw is None or not raw.strip():
        return default
    stripped = raw.strip()
    try:
        value = int(stripped)
    except ValueError:
        raise ValueError(f"{name} must be an integer, got {raw!r}") from None
    if value < minimum:
        raise ValueError(f"{name} must be >= {minimum}, got {value}")
    return value


def _normalize_choice(name: str, raw: str | None, default: str, choices: tuple[str, ...]) -> str:
    value = (raw if raw is not None else default).strip().lower() or default
    if value not in choices:
        raise ValueError(
            f"{name} must be one of {'|'.join(choices)}, got {raw!r}",
        )
    return value


@dataclass
class Config:
    gemini_api_key: str
    claude_api_key: str = ""
    openai_api_key: str = ""
    deepseek_api_key: str = ""
    nvidia_api_key: str = ""
    llm_model: str = "deepseek"
    deepseek_model: str = "deepseek-chat"
    nvidia_model: str = "meta/llama-3.1-70b-instruct"
    safety_mode: str = "strict"
    max_steps_per_task: int = 30
    step_timeout_seconds: int = 10
    environment: str = "auto"
    log_level: str = "INFO"
    log_file: str = "lldroid.log"

    @classmethod
    def from_env(cls, env_path: str | None = None) -> Config:
        if env_path:
            load_dotenv(env_path)
        else:
            load_dotenv()

        llm_model = _normalize_choice(
            "LLM_MODEL", os.getenv("LLM_MODEL"), "deepseek", LLM_MODELS,
        )
        safety_mode = _normalize_choice(
            "SAFETY_MODE", os.getenv("SAFETY_MODE"), "strict", SAFETY_MODES,
        )
        environment = _normalize_choice(
            "ENVIRONMENT", os.getenv("ENVIRONMENT"), "auto", ENVIRONMENTS,
        )
        log_level_raw = os.getenv("LOG_LEVEL", "INFO")
        log_level = (log_level_raw.strip() or "INFO").upper()

        return cls(
            gemini_api_key=os.getenv("GEMINI_API_KEY", "").strip(),
            claude_api_key=os.getenv("CLAUDE_API_KEY", "").strip(),
            openai_api_key=os.getenv("OPENAI_API_KEY", "").strip(),
            deepseek_api_key=os.getenv("DEEPSEEK_API_KEY", "").strip(),
            nvidia_api_key=os.getenv("NVIDIA_API_KEY", "").strip(),
            llm_model=llm_model,
            deepseek_model=os.getenv("DEEPSEEK_MODEL", "deepseek-chat").strip()
            or "deepseek-chat",
            nvidia_model=os.getenv(
                "NVIDIA_MODEL", "meta/llama-3.1-70b-instruct",
            ).strip() or "meta/llama-3.1-70b-instruct",
            safety_mode=safety_mode,
            max_steps_per_task=_parse_int_env("MAX_STEPS_PER_TASK", 30),
            step_timeout_seconds=_parse_int_env("STEP_TIMEOUT_SECONDS", 10),
            environment=environment,
            log_level=log_level,
            log_file=os.getenv("LOG_FILE", "lldroid.log").strip() or "lldroid.log",
        )
