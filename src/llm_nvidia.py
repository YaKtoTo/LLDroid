"""NVIDIA NIM API client (OpenAI-compatible endpoint)."""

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

DEFAULT_MODEL = "meta/llama-3.1-70b-instruct"
BASE_URL = "https://integrate.api.nvidia.com/v1"


class NvidiaClient(LLMClient):
    def __init__(self, api_key: str, default_model: str = DEFAULT_MODEL) -> None:
        self._client = AsyncOpenAI(
            api_key=api_key,
            base_url=BASE_URL,
            timeout=llm_timeout(),
            max_retries=0,
        )
        self._default_model = default_model

    @with_retry(max_retries=3, base_delay=1.0)
    async def send_message(
        self, messages: list[dict[str, object]], model: str | None = None
    ) -> LLMResponse:
        model_name = model or self._default_model

        response = await self._client.chat.completions.create(
            model=model_name,
            messages=messages,  # type: ignore[arg-type]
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
