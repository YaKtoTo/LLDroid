"""LLDroid entry point - CLI interface for the autonomous agent."""

from __future__ import annotations

import argparse
import asyncio
import logging
import sys

from rich.console import Console
from rich.progress import Progress, SpinnerColumn, TextColumn

from .audit import AuditLogger
from .checkpoint import CheckpointManager
from .config import (
    ENVIRONMENTS,
    LLM_MODELS,
    SAFETY_MODES,
    Config,
)
from .environment import create_environment
from .executor import Executor
from .guard import Guard
from .llm_client import create_llm_client
from .metrics import Metrics
from .planner import Planner
from .ui_parser import UIParser

console = Console()


def setup_logging(config: Config) -> None:
    logging.basicConfig(
        level=getattr(logging, config.log_level.upper(), logging.INFO),
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
        handlers=[
            logging.FileHandler(config.log_file, encoding="utf-8"),
            logging.StreamHandler(sys.stderr),
        ],
    )


async def run_task(task: str, config: Config) -> None:
    env = create_environment(config)
    llm = create_llm_client(config)
    try:
        executor = Executor(env)
        ui_parser = UIParser()
        guard = Guard(config.safety_mode)
        audit = AuditLogger(config.log_file.replace(".log", "_audit.log"))
        checkpoint = CheckpointManager()
        metrics = Metrics()

        planner = Planner(
            config, env, llm, executor, ui_parser, guard, audit, checkpoint, None, metrics,
        )

        with Progress(
            SpinnerColumn(),
            TextColumn("[progress.description]{task.description}"),
            console=console,
        ) as progress:
            task_id = progress.add_task(f"Running: {task[:60]}...", total=None)
            result = await planner.run(task)
            progress.stop_task(task_id)

        console.print(planner.format_result(result))
    finally:
        await llm.aclose()


async def interactive_mode(config: Config) -> None:
    env = create_environment(config)
    llm = create_llm_client(config)
    try:
        executor = Executor(env)
        ui_parser = UIParser()
        guard = Guard(config.safety_mode)
        audit = AuditLogger(config.log_file.replace(".log", "_audit.log"))
        checkpoint = CheckpointManager()
        metrics = Metrics()

        planner = Planner(
            config, env, llm, executor, ui_parser,
            guard, audit, checkpoint, None, metrics,
        )

        console.print("[bold green]LLDroid agent ready.[/] Type a task or [bold]/quit[/]")
        console.print(f"Model: {config.llm_model} | Safety: {config.safety_mode}")
        console.print()

        while True:
            try:
                task = console.input("[bold]> [/]")
            except (EOFError, KeyboardInterrupt):
                console.print("\nGoodbye!")
                break

            task = task.strip()
            if not task:
                continue
            if task.lower() in ("/quit", "/exit", "/q"):
                console.print("Goodbye!")
                break

            result = await planner.run(task)
            console.print(planner.format_result(result))
            console.print()
    finally:
        await llm.aclose()


async def main() -> None:
    parser = argparse.ArgumentParser(
        description="LLDroid - Autonomous AI agent for Android",
    )
    parser.add_argument(
        "--task", "-t", type=str, help="Task to execute (one-shot mode)",
    )
    parser.add_argument(
        "--model", "-m", type=str, choices=LLM_MODELS,
        help="LLM model (gemini|claude|openai|deepseek|nvidia)",
    )
    parser.add_argument(
        "--env", type=str, choices=ENVIRONMENTS,
        help="Environment (auto|mock|pcadb|termux|native)",
    )
    parser.add_argument(
        "--verbose", "-v", action="store_true", help="Enable debug logging",
    )
    parser.add_argument(
        "--safety", type=str, choices=SAFETY_MODES,
        help="Safety mode (strict|normal|permissive)",
    )

    args = parser.parse_args()
    try:
        config = Config.from_env()
    except ValueError as e:
        print(f"Configuration error: {e}", file=sys.stderr)
        raise SystemExit(2) from None

    if args.model:
        config.llm_model = args.model.strip().lower()
    if args.env:
        config.environment = args.env.strip().lower()
    if args.verbose:
        config.log_level = "DEBUG"
    if args.safety:
        config.safety_mode = args.safety.strip().lower()

    setup_logging(config)

    if args.task:
        await run_task(args.task, config)
    else:
        await interactive_mode(config)


if __name__ == "__main__":
    asyncio.run(main())
