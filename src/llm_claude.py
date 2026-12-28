"""Claude API client via anthropic SDK."""

from __future__ import annotations

import logging
from typing import Any

from anthropic import AsyncAnthropic

from .llm_client import (
    LLMClient,
    LLMResponse,
    TokenUsage,
    llm_timeout,
    parse_json_safe,
    with_retry,
)

logger = logging.getLogger(__name__)

DEFAULT_MODEL = "claude-sonnet-4-5"


class ClaudeClient(LLMClient):
    def __init__(self, api_key: str) -> None:
        self._client = AsyncAnthropic(
            api_key=api_key,
            timeout=llm_timeout(),
            max_retries=0,
        )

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

    async def aclose(self) -> None:
        await self._client.close()


def _parse_data_url(url: str) -> tuple[str, str] | None:
    if not url.startswith("data:") or ";base64," not in url:
        return None
    header, _, data = url.partition(";base64,")
    media_type = header[len("data:"):] or "image/png"
    if not media_type.startswith("image/"):
        return None
    return media_type, data


def _convert_content(content: object) -> str | list[dict[str, Any]]:
    if not isinstance(content, list):
        return str(content)

    blocks: list[dict[str, Any]] = []
    for item in content:
        if not isinstance(item, dict):
            blocks.append({"type": "text", "text": str(item)})
            continue
        kind = item.get("type")
        if kind == "text":
            blocks.append({"type": "text", "text": str(item.get("text", ""))})
        elif kind == "image_url":
            image = item.get("image_url")
            url = image.get("url") if isinstance(image, dict) else image
            parsed = _parse_data_url(str(url or ""))
            if parsed is not None:
                media_type, data = parsed
                blocks.append({
                    "type": "image",
                    "source": {
                        "type": "base64",
                        "media_type": media_type,
                        "data": data,
                    },
                })
            else:
                blocks.append({"type": "text", "text": "[image omitted]"})
    if not blocks:
        return ""
    return blocks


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
            user_messages.append({"role": role, "content": _convert_content(content)})

    return system_prompt, user_messages
