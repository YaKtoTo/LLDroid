"""Bridge module — synchronous entry point for Chaquopy integration."""

import asyncio
import json
import os
import sys

_PROJECT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, _PROJECT_DIR)


def run_agent(task: str, api_key: str = "", model: str = "deepseek") -> str:
    loop = asyncio.new_event_loop()
    try:
        result_data = loop.run_until_complete(_execute(task, api_key, model))
        return json.dumps(result_data, ensure_ascii=False, indent=2)
    except Exception as e:
        return json.dumps({"success": False, "error": str(e)})
    finally:
        loop.close()


async def _execute(task: str, api_key: str, model: str) -> dict:
    from src.config import Config
    from src.environment import create_environment
    from src.executor import Executor
    from src.guard import Guard
    from src.llm_client import create_llm_client
    from src.planner import Planner
    from src.ui_parser import UIParser

    config = Config(
        gemini_api_key="",
        claude_api_key="",
        openai_api_key="",
        deepseek_api_key=api_key,
        llm_model=model,
        deepseek_model="deepseek-v4-pro",
        safety_mode="permissive",
        environment="mock",
    )

    env = create_environment(config)
    llm = create_llm_client(config)
    executor = Executor(env)
    ui_parser = UIParser()
    guard = Guard(config.safety_mode)
    planner = Planner(config, env, llm, executor, ui_parser, guard)

    result = await planner.run(task)
    return {
        "success": result.success,
        "state": result.final_state,
        "steps": result.steps_completed,
        "duration_ms": result.total_duration_ms,
        "error": result.error,
        "output": planner.format_result(result),
    }
