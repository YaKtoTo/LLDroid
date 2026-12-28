#!/usr/bin/env python3
"""Real E2E test — PCADBEnvironment + DeepSeek on actual device."""

import asyncio
import sys
import os

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from src.config import Config
from src.env_pcadb import PCADBEnvironment
from src.executor import Executor
from src.guard import Guard
from src.llm_client import create_llm_client
from src.planner import Planner
from src.ui_parser import UIParser


async def main() -> None:
    config = Config.from_env()
    config.safety_mode = "permissive"
    env = PCADBEnvironment()
    llm = create_llm_client(config)
    executor = Executor(env)
    ui_parser = UIParser()
    guard = Guard(config.safety_mode)
    planner = Planner(config, env, llm, executor, ui_parser, guard)

    print("[1/3] Capturing current screen...")
    ui = env.get_ui_dump()
    screen = ui_parser.parse_dump(ui)

    clickable = [e for e in screen.elements if e.clickable and e.text]
    print(f"      Package: {screen.package}")
    print(f"      {len(clickable)} interactive elements found")
    for e in clickable[:10]:
        print(f"        [{e.index}] {e.text[:30]} ({e.center[0]},{e.center[1]})")

    task = sys.argv[1] if len(sys.argv) > 1 else "Describe what you see on screen, then tap done"
    print(f"\n[2/3] Task: {task}")
    print("-" * 50)
    result = await planner.run(task)
    print(planner.format_result(result))
    if not getattr(result, "success", False):
        raise SystemExit(1)


if __name__ == "__main__":
    asyncio.run(main())
