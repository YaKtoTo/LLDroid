#!/usr/bin/env python3
"""Phase II.3 — Real device scenario tests."""

import asyncio
import sys
import os
import time

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from src.config import Config
from src.env_pcadb import PCADBEnvironment
from src.executor import Executor
from src.guard import Guard
from src.llm_client import create_llm_client
from src.planner import Planner
from src.ui_parser import UIParser

SCENARIOS = [
    ("Press HOME key to go to home screen", []),
    ("Open Settings app", []),
    ("Take a screenshot of the current screen", []),
    ("Go back to home screen using the HOME button", []),
    ("Open Chrome browser if available, otherwise tell me it is not installed", []),
]


async def run_scenario(name: str, task: str, config: Config, env: PCADBEnvironment) -> dict:
    llm = create_llm_client(config)
    executor = Executor(env)
    ui_parser = UIParser()
    guard = Guard(config.safety_mode)
    planner = Planner(config, env, llm, executor, ui_parser, guard)

    t0 = time.perf_counter()
    result = await planner.run(task)
    elapsed = time.perf_counter() - t0

    return {
        "name": name,
        "task": task,
        "success": result.success,
        "steps": result.steps_completed,
        "time_s": round(elapsed, 1),
        "final_state": result.final_state,
        "error": result.error,
    }


async def main() -> None:
    config = Config.from_env()
    config.safety_mode = "permissive"
    config.max_steps_per_task = 10
    env = PCADBEnvironment()

    results = []
    for i, (name, _) in enumerate(SCENARIOS):
        task = name
        print(f"\n{'=' * 55}")
        print(f" Scenario {i + 1}/{len(SCENARIOS)}: {name}")
        print(f" Task: {task}")
        print(f"{'=' * 55}")
        r = await run_scenario(name, task, config, env)
        results.append(r)
        print(f" Result: {'PASS' if r['success'] else 'FAIL'} | "
              f"Steps: {r['steps']} | Time: {r['time_s']}s | State: {r['final_state']}")
        if r["error"]:
            print(f" Error: {r['error']}")

    print(f"\n{'=' * 55}")
    print(" SUMMARY")
    print(f"{'=' * 55}")
    passed = sum(1 for r in results if r["success"])
    total_time = sum(r["time_s"] for r in results)
    print(f"{'Scenario':<45} {'Result':<8} {'Steps':<7} {'Time':<8}")
    print("-" * 70)
    for r in results:
        status = "PASS" if r["success"] else "FAIL"
        print(f"{r['name']:<45} {status:<8} {r['steps']:<7} {r['time_s']}s")
    print("-" * 70)
    print(f"Total: {passed}/{len(results)} passed, {total_time:.0f}s total")
    if passed != len(results):
        raise SystemExit(1)


if __name__ == "__main__":
    asyncio.run(main())
