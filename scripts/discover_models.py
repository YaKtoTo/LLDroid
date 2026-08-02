#!/usr/bin/env python3
"""Discover available DeepSeek models via API and update config."""

import asyncio
import json
import os
import sys

import httpx
from dotenv import load_dotenv

load_dotenv()

API_KEY = os.getenv("DEEPSEEK_API_KEY", "")
BASE_URL = "https://api.deepseek.com"
MODELS_URL = f"{BASE_URL}/models"


async def discover_models(api_key: str | None = None) -> list[dict[str, str]]:
    key = api_key or API_KEY
    if not key:
        print("Error: DEEPSEEK_API_KEY not set in .env")
        sys.exit(1)

    async with httpx.AsyncClient(timeout=15) as client:
        resp = await client.get(
            MODELS_URL,
            headers={"Authorization": f"Bearer {key}"},
        )
        resp.raise_for_status()
        data = resp.json()
        models = data.get("data", [])
        return [
            {"id": m["id"], "owned_by": m.get("owned_by", "")}
            for m in models
        ]


async def test_model(api_key: str, model_id: str) -> dict[str, object]:
    from openai import AsyncOpenAI

    client = AsyncOpenAI(api_key=api_key, base_url=BASE_URL)
    resp = await client.chat.completions.create(
        model=model_id,
        messages=[{"role": "user", "content": "Say hi in 1 word"}],
        max_tokens=10,
    )
    return {
        "status": "ok",
        "model": model_id,
        "response": resp.choices[0].message.content,
        "tokens": resp.usage.total_tokens if resp.usage else 0,
    }


async def main() -> None:
    print("Discovering DeepSeek models...\n")
    models = await discover_models()

    if not models:
        print("No models found!")
        return

    print(f"Found {len(models)} model(s):\n")
    print(f"{'ID':<25} {'Provider':<15} {'Status':<10}")
    print("-" * 55)

    for m in models:
        try:
            result = await test_model(API_KEY, m["id"])
            status = "OK"
            extra = f" | resp: {result['response']}"
        except Exception as e:
            status = "FAIL"
            extra = f" | error: {e}"

        print(f"{m['id']:<25} {m.get('owned_by', ''):<15} {status:<10}{extra}")

    print()
    print("To use a specific model, set in .env:")
    print(f"  DEEPSEEK_MODEL={models[0]['id']}")


if __name__ == "__main__":
    asyncio.run(main())
