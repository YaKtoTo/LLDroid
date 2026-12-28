"""OpenAI / GPT-4o API client via openai SDK."""

from __future__ import annotations

import logging

from openai import AsyncOpenAI

from .llm_client import (
    LLMClient,
    LLMResponse,
    TokenUsage,
    llm_timeout,
    parse_json_safe,
    with_retry,
)

logger = logging.getLogger(__name__)

DEFAULT_MODEL = "gpt-4o-mini"


class OpenAIClient(LLMClient):
    def __init__(self, api_key: str) -> None:
        self._client = AsyncOpenAI(
            api_key=api_key,
            timeout=llm_timeout(),
            max_retries=0,
        )

    @with_retry(max_retries=3, base_delay=1.0)
    async def send_message(
        self, messages: list[dict[str, object]], model: str | None = None
    ) -> LLMResponse:
        model_name = model or DEFAULT_MODEL

        response = await self._client.chat.completions.create(  # type: ignore[call-overload]
            model=model_name,
            messages=messages,
            response_format={"type": "json_object"},
        )

        choice = response.choices[0]
        text = choice.message.content or ""

        usage = None
        if response.usage:
            usage = TokenUsage(
                prompt_tokens=response.usage.prompt_tokens,
                completion_tokens=response.usage.completion_tokens,
                total_tokens=response.usage.total_tokens,
            )

        return LLMResponse(
            content=text,
            json=parse_json_safe(text),
            usage=usage,
            model=model_name,
        )

    async def aclose(self) -> None:
        await self._client.close()
