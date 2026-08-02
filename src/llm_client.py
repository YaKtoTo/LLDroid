"""LLM client abstraction and implementations."""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass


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
