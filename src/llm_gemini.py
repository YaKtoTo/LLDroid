"""Gemini API client via google-genai SDK."""

from __future__ import annotations

import logging

from google import genai
from google.genai import types

from .llm_client import (
    LLM_TIMEOUT_SECONDS,
    LLMClient,
    LLMResponse,
    TokenUsage,
    parse_json_safe,
    with_retry,
)

logger = logging.getLogger(__name__)

DEFAULT_MODEL = "gemini-2.5-flash"


class GeminiClient(LLMClient):
    def __init__(self, api_key: str) -> None:
        self._client = genai.Client(
            api_key=api_key,
            http_options=types.HttpOptions(timeout=int(LLM_TIMEOUT_SECONDS * 1000)),
        )

    @with_retry(max_retries=3, base_delay=1.0)
    async def send_message(
        self, messages: list[dict[str, object]], model: str | None = None
    ) -> LLMResponse:
        model_name = model or DEFAULT_MODEL
        contents, system_prompt = _convert_messages(messages)

        config: dict[str, object] = {"response_mime_type": "application/json"}
        if system_prompt:
            config["system_instruction"] = system_prompt

        response = await self._client.aio.models.generate_content(
            model=model_name,
            contents=contents,  # type: ignore[arg-type]
            config=config,  # type: ignore[arg-type]
        )

        text = response.text or ""
        usage = None
        if response.usage_metadata:
            usage = TokenUsage(
                prompt_tokens=response.usage_metadata.prompt_token_count or 0,
                completion_tokens=response.usage_metadata.candidates_token_count or 0,
                total_tokens=response.usage_metadata.total_token_count or 0,
            )

        return LLMResponse(
            content=text,
            json=parse_json_safe(text),
            usage=usage,
            model=model_name,
        )

    async def aclose(self) -> None:
        await self._client.aio.aclose()


def _parse_data_url(url: str) -> tuple[str, str] | None:
    if not url.startswith("data:") or ";base64," not in url:
        return None
    header, _, data = url.partition(";base64,")
    media_type = header[len("data:"):] or "image/png"
    if not media_type.startswith("image/"):
        return None
    return media_type, data


def _convert_parts(content: object) -> list[dict[str, object]]:
    if not isinstance(content, list):
        return [{"text": str(content)}]

    parts: list[dict[str, object]] = []
    for item in content:
        if not isinstance(item, dict):
            parts.append({"text": str(item)})
            continue
        kind = item.get("type")
        if kind == "text":
            parts.append({"text": str(item.get("text", ""))})
        elif kind == "image_url":
            image = item.get("image_url")
            url = image.get("url") if isinstance(image, dict) else image
            parsed = _parse_data_url(str(url or ""))
            if parsed is not None:
                media_type, data = parsed
                parts.append({
                    "inline_data": {
                        "mime_type": media_type,
                        "data": data,
                    },
                })
            else:
                parts.append({"text": "[image omitted]"})
    if not parts:
        parts.append({"text": ""})
    return parts


def _convert_messages(
    messages: list[dict[str, object]],
) -> tuple[list[dict[str, object]], str | None]:
    contents: list[dict[str, object]] = []
    system_prompt: str | None = None

    for msg in messages:
        role = str(msg.get("role", ""))
        content = msg.get("content", "")
        if role == "system":
            system_prompt = str(content)
        elif role == "user":
            contents.append({"role": "user", "parts": _convert_parts(content)})
        elif role == "assistant":
            contents.append({"role": "model", "parts": _convert_parts(content)})

    return contents, system_prompt
