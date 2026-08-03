"""LLDroid entry point — CLI interface and HTTP server for app integration."""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

from rich.console import Console
from rich.progress import Progress, SpinnerColumn, TextColumn

from .audit import AuditLogger
from .checkpoint import CheckpointManager
from .config import Config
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


async def interactive_mode(config: Config) -> None:
    env = create_environment(config)
    llm = create_llm_client(config)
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


async def main() -> None:
    parser = argparse.ArgumentParser(
        description="LLDroid — Autonomous AI agent for Android",
    )
    parser.add_argument(
        "--task", "-t", type=str, help="Task to execute (one-shot mode)",
    )
    parser.add_argument(
        "--model", "-m", type=str, help="LLM model (gemini|claude|openai|deepseek)",
    )
    parser.add_argument(
        "--env", type=str, help="Environment (auto|mock|termux|native)",
    )
    parser.add_argument(
        "--verbose", "-v", action="store_true", help="Enable debug logging",
    )
    parser.add_argument(
        "--safety", type=str, help="Safety mode (strict|normal|permissive)",
    )
    parser.add_argument(
        "--server", action="store_true", help="Start HTTP server on localhost:8765",
    )
    parser.add_argument(
        "--port", type=int, default=8765, help="HTTP server port (default 8765)",
    )

    args = parser.parse_args()
    config = Config.from_env()

    if args.model:
        config.llm_model = args.model
    if args.env:
        config.environment = args.env
    if args.verbose:
        config.log_level = "DEBUG"
    if args.safety:
        config.safety_mode = args.safety

    setup_logging(config)

    if args.server:
        run_server(config, args.port)
    elif args.task:
        await run_task(args.task, config)
    else:
        await interactive_mode(config)


if __name__ == "__main__":
    asyncio.run(main())


def run_server(config: Config, port: int) -> None:
    config.safety_mode = "permissive"

    env = create_environment(config)
    llm = create_llm_client(config)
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

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self) -> None:
            if self.path != "/run":
                self.send_error(404)
                return
            length = int(self.headers.get("Content-Length", 0))
            body = self.rfile.read(length)
            try:
                data = json.loads(body)
                task = data.get("task", "")
            except json.JSONDecodeError:
                self.send_error(400, "Invalid JSON")
                return
            if not task:
                self.send_error(400, "Missing 'task' field")
                return

            result = asyncio.run(planner.run(task))
            response = {
                "success": result.success,
                "state": result.final_state,
                "steps": result.steps_completed,
                "duration_ms": result.total_duration_ms,
                "error": result.error,
                "output": planner.format_result(result),
            }
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps(response, ensure_ascii=False).encode())

        def log_message(self, fmt: str, *args: object) -> None:
            pass

    server = HTTPServer(("127.0.0.1", port), Handler)
    console.print(f"[bold green]LLDroid server listening on http://127.0.0.1:{port}/run[/]")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        console.print("\nShutting down...")
        server.shutdown()
