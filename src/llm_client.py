"""LLM client abstraction, factory, and retry utilities."""

from __future__ import annotations

import asyncio
import contextlib
import json
import logging
from abc import ABC, abstractmethod
from collections.abc import Callable
from dataclasses import dataclass
from functools import wraps
from typing import TYPE_CHECKING, Any

if TYPE_CHECKING:
    from .config import Config

logger = logging.getLogger(__name__)


@dataclass
class TokenUsage:
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int


@dataclass
class LLMResponse:
    content: str
    json: dict[str, object] | None = None
    usage: TokenUsage | None = None
    model: str = ""


class LLMClient(ABC):
    @abstractmethod
    async def send_message(
        self, messages: list[dict[str, object]], model: str | None = None
    ) -> LLMResponse: ...


def parse_json_safe(text: str) -> dict[str, object] | None:
    with contextlib.suppress(json.JSONDecodeError, TypeError):
        return json.loads(text)  # type: ignore[no-any-return]
    return None


def with_retry(
    max_retries: int = 3,
    base_delay: float = 1.0,
    max_delay: float = 30.0,
) -> Callable[..., Any]:
    def decorator(func: Callable[..., Any]) -> Callable[..., Any]:
        @wraps(func)
        async def wrapper(*args: Any, **kwargs: Any) -> Any:
            last_exception: Exception | None = None
            for attempt in range(max_retries):
                try:
                    return await func(*args, **kwargs)
                except Exception as e:
                    last_exception = e
                    if attempt == max_retries - 1:
                        raise
                    delay = min(base_delay * (2 ** attempt), max_delay)
                    logger.warning(
                        "LLM API call failed (attempt %d/%d), retrying in %.1fs: %s",
                        attempt + 1,
                        max_retries,
                        delay,
                        e,
                    )
                    await asyncio.sleep(delay)
            raise last_exception  # type: ignore[misc]
        return wrapper
    return decorator


def create_llm_client(config: Config) -> LLMClient:
    model = config.llm_model

    if model == "gemini":
        from .llm_gemini import GeminiClient
        return GeminiClient(api_key=config.gemini_api_key)
    elif model == "claude":
        from .llm_claude import ClaudeClient
        return ClaudeClient(api_key=config.claude_api_key)
    elif model == "openai":
        from .llm_openai import OpenAIClient
        return OpenAIClient(api_key=config.openai_api_key)
    elif model == "deepseek":
        from .llm_deepseek import DeepSeekClient
        return DeepSeekClient(
            api_key=config.deepseek_api_key,
            default_model=config.deepseek_model,
        )
    elif model == "nvidia":
        from .llm_nvidia import NvidiaClient
        return NvidiaClient(
            api_key=config.nvidia_api_key,
            default_model=config.nvidia_model,
        )
    else:
        raise ValueError(f"Unknown LLM model: {model}")
