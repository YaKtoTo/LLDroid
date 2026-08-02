"""Claude API client via anthropic SDK."""

from __future__ import annotations

import logging

from anthropic import AsyncAnthropic

from .llm_client import LLMClient, LLMResponse, TokenUsage, parse_json_safe, with_retry

logger = logging.getLogger(__name__)

DEFAULT_MODEL = "claude-3-5-sonnet-20241022"


class ClaudeClient(LLMClient):
    def __init__(self, api_key: str) -> None:
        self._client = AsyncAnthropic(api_key=api_key)

    @with_retry(max_retries=3, base_delay=1.0)
    async def send_message(
        self, messages: list[dict[str, object]], model: str | None = None
    ) -> LLMResponse:
        model_name = model or DEFAULT_MODEL
        system_prompt, user_messages = _convert_messages(messages)

        kwargs: dict[str, object] = {
            "model": model_name,
            "max_tokens": 4096,
            "messages": user_messages,
        }
        if system_prompt:
            kwargs["system"] = system_prompt

        response = await self._client.messages.create(**kwargs)  # type: ignore[call-overload]

        text = ""
        for block in response.content:
            if getattr(block, "type", None) == "text":
                text += block.text

        usage = None
        if response.usage:
            usage = TokenUsage(
                prompt_tokens=response.usage.input_tokens,
                completion_tokens=response.usage.output_tokens,
                total_tokens=response.usage.input_tokens + response.usage.output_tokens,
            )

        return LLMResponse(
            content=text,
            json=parse_json_safe(text),
            usage=usage,
            model=model_name,
        )


def _convert_messages(
    messages: list[dict[str, object]],
) -> tuple[str | None, list[dict[str, object]]]:
    system_prompt: str | None = None
    user_messages: list[dict[str, object]] = []

    for msg in messages:
        role = str(msg.get("role", ""))
        content = msg.get("content", "")
        if role == "system":
            system_prompt = str(content)
        else:
            user_messages.append({"role": role, "content": content})

    return system_prompt, user_messages
