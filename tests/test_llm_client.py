"""Tests for LLM client module."""

import json
from unittest.mock import AsyncMock

import pytest

from src.config import Config
from src.llm_client import (
    LLMResponse,
    TokenUsage,
    create_llm_client,
    parse_json_safe,
    with_retry,
)


class TestTokenUsage:
    def test_create(self) -> None:
        usage = TokenUsage(prompt_tokens=100, completion_tokens=50, total_tokens=150)
        assert usage.prompt_tokens == 100
        assert usage.completion_tokens == 50
        assert usage.total_tokens == 150


class TestLLMResponse:
    def test_create(self) -> None:
        resp = LLMResponse(content="hello", model="test-model")
        assert resp.content == "hello"
        assert resp.model == "test-model"
        assert resp.json is None
        assert resp.usage is None

    def test_with_json(self) -> None:
        data = {"action": "tap", "params": {"x": 1, "y": 2}}
        resp = LLMResponse(content=json.dumps(data), json=data)
        assert resp.json == data


class TestParseJsonSafe:
    def test_valid_json(self) -> None:
        result = parse_json_safe('{"key": "value"}')
        assert result == {"key": "value"}

    def test_invalid_json(self) -> None:
        result = parse_json_safe("not json")
        assert result is None

    def test_empty_string(self) -> None:
        result = parse_json_safe("")
        assert result is None

    def test_none_like(self) -> None:
        result = parse_json_safe("null")
        assert result is None


class TestWithRetry:
    @pytest.mark.asyncio
    async def test_success_first_try(self) -> None:
        impl = AsyncMock(return_value="ok")

        @with_retry(max_retries=3)
        async def func() -> str:
            return await impl()

        result = await func()
        assert result == "ok"
        assert impl.call_count == 1

    @pytest.mark.asyncio
    async def test_success_after_retries(self) -> None:
        impl = AsyncMock(side_effect=[ConnectionError("fail1"), ConnectionError("fail2"), "ok"])

        @with_retry(max_retries=3, base_delay=0.01)
        async def func() -> str:
            return await impl()

        result = await func()
        assert result == "ok"
        assert impl.call_count == 3

    @pytest.mark.asyncio
    async def test_all_retries_fail(self) -> None:
        impl = AsyncMock(side_effect=ConnectionError("always fail"))

        @with_retry(max_retries=3, base_delay=0.01)
        async def func() -> str:
            return await impl()

        with pytest.raises(ConnectionError, match="always fail"):
            await func()
        assert impl.call_count == 3


class TestCreateLLMClient:
    def test_gemini(self) -> None:
        config = Config(gemini_api_key="test", llm_model="gemini")
        client = create_llm_client(config)
        assert type(client).__name__ == "GeminiClient"

    def test_claude(self) -> None:
        config = Config(gemini_api_key="", claude_api_key="test", llm_model="claude")
        client = create_llm_client(config)
        assert type(client).__name__ == "ClaudeClient"

    def test_openai(self) -> None:
        config = Config(gemini_api_key="", openai_api_key="test", llm_model="openai")
        client = create_llm_client(config)
        assert type(client).__name__ == "OpenAIClient"

    def test_deepseek(self) -> None:
        config = Config(gemini_api_key="", deepseek_api_key="test", llm_model="deepseek")
        client = create_llm_client(config)
        assert type(client).__name__ == "DeepSeekClient"

    def test_nvidia(self) -> None:
        config = Config(gemini_api_key="", nvidia_api_key="test", llm_model="nvidia")
        client = create_llm_client(config)
        assert type(client).__name__ == "NvidiaClient"

    def test_unknown(self) -> None:
        config = Config(gemini_api_key="test", llm_model="unknown")
        with pytest.raises(ValueError, match="Unknown LLM model"):
            create_llm_client(config)


class TestDeepSeekClient:
    def test_default_model(self) -> None:
        from src.llm_deepseek import DEFAULT_MODEL
        assert DEFAULT_MODEL == "deepseek-chat"

    def test_base_url(self) -> None:
        config = Config(gemini_api_key="", deepseek_api_key="test", llm_model="deepseek")
        client = create_llm_client(config)
        assert client._client.base_url.host == "api.deepseek.com"  # type: ignore[union-attr]


class TestNvidiaClient:
    def test_default_model(self) -> None:
        from src.llm_nvidia import DEFAULT_MODEL
        assert DEFAULT_MODEL == "meta/llama-3.1-70b-instruct"

    def test_base_url(self) -> None:
        config = Config(gemini_api_key="", nvidia_api_key="test", llm_model="nvidia")
        client = create_llm_client(config)
        assert client._client.base_url.host == "integrate.api.nvidia.com"  # type: ignore[union-attr]

