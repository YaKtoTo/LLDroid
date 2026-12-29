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

import httpx

if TYPE_CHECKING:
    from .config import Config

logger = logging.getLogger(__name__)

LLM_TIMEOUT_SECONDS = 30.0


def llm_timeout() -> float:
    # openai>=3/anthropic>=2 перешли на httpx2, а старые версии ждут httpx;
    # обычное число секунд принимают оба поколения SDK без конфликта типов.
    return LLM_TIMEOUT_SECONDS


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

    async def aclose(self) -> None:  # noqa: B027
        """Release any underlying network resources."""

    async def close(self) -> None:
        await self.aclose()


def parse_json_safe(text: str) -> dict[str, object] | None:
    with contextlib.suppress(json.JSONDecodeError, TypeError):
        result = json.loads(text)
        if isinstance(result, dict):
            return result
    return None


def _status_code(exc: BaseException) -> int | None:
    for attr in ("status_code", "http_status"):
        value = getattr(exc, attr, None)
        if isinstance(value, int):
            return value
    response = getattr(exc, "response", None)
    if response is not None:
        value = getattr(response, "status_code", None)
        if isinstance(value, int):
            return value
    return None


def is_retryable_llm_error(exc: BaseException) -> bool:
    status = _status_code(exc)
    if status is not None:
        return status in {408, 409, 429} or status >= 500
    if isinstance(exc, (ValueError, TypeError, KeyError, AttributeError, LookupError)):
        return False
    if isinstance(exc, (asyncio.TimeoutError, TimeoutError, ConnectionError, httpx.TransportError)):
        return True
    name = type(exc).__name__.lower()
    transient_markers = (
        "timeout",
        "connection",
        "network",
        "ratelimit",
        "rate_limit",
        "internalserver",
        "servererror",
        "serviceunavailable",
        "overloaded",
        "apiconnection",
    )
    return any(marker in name for marker in transient_markers)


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
                    if attempt == max_retries - 1 or not is_retryable_llm_error(e):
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
    model = (config.llm_model or "").strip().lower()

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
