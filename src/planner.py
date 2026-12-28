"""Agent loop planner - coordinates observe-decide-execute-verify cycle."""

from __future__ import annotations

import asyncio
import json
import logging
import time
from dataclasses import dataclass
from typing import TYPE_CHECKING, cast

from pydantic import ValidationError

from .audit import AuditLogger
from .checkpoint import CheckpointManager
from .context import Context, StepRecord
from .executor import Action, ActionResult
from .metrics import Metrics
from .ui_parser import Screen, UIParser
from .vision import VisionAnnotator
from .watchdog import Watchdog

if TYPE_CHECKING:
    from .config import Config
    from .environment import Environment
    from .executor import Executor
    from .guard import Guard, GuardResult
    from .llm_client import LLMClient

logger = logging.getLogger(__name__)

LLM_TIMEOUT_SECONDS = 30.0


@dataclass
class PlanResult:
    success: bool
    task: str
    steps_completed: int = 0
    total_duration_ms: float = 0.0
    final_state: str = ""
    error: str | None = None
    context: Context | None = None


class Planner:
    def __init__(
        self,
        config: Config,
        env: Environment,
        llm: LLMClient,
        executor: Executor,
        ui_parser: UIParser,
        guard: Guard,
        audit: AuditLogger | None = None,
        checkpoint: CheckpointManager | None = None,
        watchdog: Watchdog | None = None,
        metrics: Metrics | None = None,
    ) -> None:
        self._config = config
        self._env = env
        self._llm = llm
        self._executor = executor
        self._ui_parser = ui_parser
        self._guard = guard
        self._audit = audit
        self._checkpoint = checkpoint
        self._watchdog = watchdog
        self._metrics = metrics
        self._vision = VisionAnnotator()

    def _record_task_failure(self, steps: int, total_ms: float) -> None:
        if self._metrics:
            self._metrics.record_task(False, steps, total_ms)

    async def run(self, task: str) -> PlanResult:
        ctx = Context(task=task, max_steps=self._config.max_steps_per_task)
        max_steps = self._config.max_steps_per_task
        start_time = time.perf_counter()
        consecutive_errors = 0

        if self._audit:
            self._audit.log_event("task_start", task=task)

        logger.info("Starting task: %s (max %d steps)", task, max_steps)

        for _step in range(max_steps):
            step_num = len(ctx.steps) + 1
            logger.info("--- Step %d/%d ---", step_num, max_steps)

            if self._watchdog:
                self._watchdog.ping()

            try:
                try:
                    screen = await self._observe()
                except Exception as e:
                    logger.warning("Failed to observe screen at step %d: %s", step_num, e)
                    consecutive_errors += 1
                    if consecutive_errors >= 3:
                        total_ms = (time.perf_counter() - start_time) * 1000
                        self._record_task_failure(len(ctx.steps), total_ms)
                        return PlanResult(
                            success=False,
                            task=task,
                            steps_completed=len(ctx.steps),
                            total_duration_ms=total_ms,
                            final_state="error",
                            error=f"Failed to observe screen: {e}",
                            context=ctx,
                        )
                    continue

                ctx.update_screen(screen)

                action = await self._decide(ctx)
                if action is None:
                    consecutive_errors += 1
                    if consecutive_errors >= 3:
                        total_ms = (time.perf_counter() - start_time) * 1000
                        self._record_task_failure(len(ctx.steps), total_ms)
                        return PlanResult(
                            success=False,
                            task=task,
                            steps_completed=len(ctx.steps),
                            total_duration_ms=total_ms,
                            final_state="error",
                            error="LLM returned no valid action after 3 attempts",
                            context=ctx,
                        )
                    continue

                guard_result = self._validate(action)
                if not guard_result.allowed:
                    if guard_result.requires_confirmation:
                        if not self._guard.request_user_confirmation(action):
                            error_msg = f"User denied action: {guard_result.reason}"
                            logger.warning(error_msg)
                            ctx.add_step(StepRecord(
                                step_number=step_num,
                                action=action,
                                result=ActionResult(
                                    success=False, action=action, error=error_msg,
                                ),
                            ))
                            total_ms = (time.perf_counter() - start_time) * 1000
                            self._record_task_failure(len(ctx.steps), total_ms)
                            return PlanResult(
                                success=False, task=task,
                                steps_completed=len(ctx.steps),
                                total_duration_ms=total_ms,
                                final_state="denied", error=error_msg, context=ctx,
                            )
                    else:
                        error_msg = f"Action blocked: {guard_result.reason}"
                        logger.warning(error_msg)
                        ctx.add_step(StepRecord(
                            step_number=step_num,
                            action=action,
                            result=ActionResult(
                                success=False, action=action, error=error_msg,
                            ),
                        ))
                        consecutive_errors += 1
                        if consecutive_errors >= 3:
                            total_ms = (time.perf_counter() - start_time) * 1000
                            self._record_task_failure(len(ctx.steps), total_ms)
                            return PlanResult(
                                success=False, task=task,
                                steps_completed=len(ctx.steps),
                                total_duration_ms=total_ms,
                                final_state="error",
                                error=f"Too many blocked actions: {error_msg}",
                                context=ctx,
                            )
                        continue

                result = await self._execute(action)
                try:
                    screen_after = await self._observe()
                except Exception as e:
                    logger.warning("Failed to observe screen after action: %s", e)
                    result = ActionResult(
                        success=False,
                        action=action,
                        output=result.output,
                        error=f"Post-action observe failed: {e}",
                        duration_ms=result.duration_ms,
                    )
                    screen_after = Screen()
                ctx.update_screen(screen_after)

                if action.action == "screenshot" and result.screenshot_after:
                    ctx.update_screenshot(result.screenshot_after)

                record = StepRecord(
                    step_number=step_num,
                    action=action,
                    result=result,
                    screen_before=screen,
                    screen_after=screen_after,
                )
                ctx.add_step(record)

                if self._audit:
                    self._audit.log_action(action, result, level=guard_result.level.value.upper())

                if self._metrics:
                    self._metrics.record_action(action.action)

                if self._checkpoint and step_num % 5 == 0:
                    self._checkpoint.save(ctx)

                if action.action == "done":
                    total_ms = (time.perf_counter() - start_time) * 1000
                    logger.info("Task completed in %d steps (%.0fms)", len(ctx.steps), total_ms)
                    if self._metrics:
                        self._metrics.record_task(True, len(ctx.steps), total_ms)
                    return PlanResult(
                        success=True, task=task,
                        steps_completed=len(ctx.steps),
                        total_duration_ms=total_ms,
                        final_state="done",
                        context=ctx,
                    )

                if action.action == "fail":
                    total_ms = (time.perf_counter() - start_time) * 1000
                    logger.warning("Task failed after %d steps: %s", len(ctx.steps), result.error)
                    self._record_task_failure(len(ctx.steps), total_ms)
                    return PlanResult(
                        success=False, task=task,
                        steps_completed=len(ctx.steps),
                        total_duration_ms=total_ms,
                        final_state="fail",
                        error=result.error,
                        context=ctx,
                    )

                if result.success:
                    consecutive_errors = 0
                else:
                    consecutive_errors += 1
                    if consecutive_errors >= 3:
                        total_ms = (time.perf_counter() - start_time) * 1000
                        self._record_task_failure(len(ctx.steps), total_ms)
                        return PlanResult(
                            success=False, task=task,
                            steps_completed=len(ctx.steps),
                            total_duration_ms=total_ms,
                            final_state="error",
                            error=f"Too many consecutive errors: {result.error}",
                            context=ctx,
                        )

            except Exception as e:
                logger.exception("Unexpected error at step %d", step_num)
                consecutive_errors += 1
                if consecutive_errors >= 3:
                    total_ms = (time.perf_counter() - start_time) * 1000
                    self._record_task_failure(len(ctx.steps), total_ms)
                    return PlanResult(
                        success=False, task=task,
                        steps_completed=len(ctx.steps),
                        total_duration_ms=total_ms,
                        final_state="error", error=str(e), context=ctx,
                    )

        total_ms = (time.perf_counter() - start_time) * 1000
        logger.warning("Task timed out after %d steps", max_steps)
        self._record_task_failure(len(ctx.steps), total_ms)
        return PlanResult(
            success=False, task=task,
            steps_completed=len(ctx.steps),
            total_duration_ms=total_ms,
            final_state="timeout",
            error=f"Reached max steps ({max_steps})",
            context=ctx,
        )

    async def _observe(self) -> Screen:
        xml = await asyncio.to_thread(self._env.get_ui_dump)
        if not xml or not xml.strip():
            raise RuntimeError("UI dump is empty")
        return await asyncio.to_thread(self._ui_parser.parse_dump, xml)

    async def _decide(self, ctx: Context) -> Action | None:
        use_vision = ctx.current_screenshot is not None and ctx.current_screen is not None
        screenshot_for_llm: bytes | None = None
        if use_vision and ctx.current_screenshot is not None and ctx.current_screen is not None:
            try:
                screenshot_for_llm = await asyncio.to_thread(
                    self._vision.annotate,
                    ctx.current_screenshot,
                    ctx.current_screen,
                )
            except Exception as e:
                logger.warning("Vision annotation failed, falling back to text-only: %s", e)
                use_vision = False
                screenshot_for_llm = None

        last_error = ""
        try:
            for attempt in range(3):
                if use_vision:
                    messages = ctx.to_llm_messages_with_vision(
                        self._ui_parser, screenshot_for_llm,
                    )
                else:
                    messages = ctx.to_llm_messages(self._ui_parser)

                if last_error:
                    messages.append({
                        "role": "user",
                        "content": (
                            f"Your previous response was invalid: {last_error}. "
                            "Respond ONLY with a valid JSON object matching the required schema."
                        ),
                    })

                response = await asyncio.wait_for(
                    self._llm.send_message(messages),
                    timeout=LLM_TIMEOUT_SECONDS,
                )
                data: dict[str, object] | None = response.json
                if not isinstance(data, dict):
                    data = _extract_json(response.content)
                if not isinstance(data, dict):
                    last_error = "response is not a JSON object"
                    logger.warning(
                        "LLM response is not JSON (attempt %d/3): %s",
                        attempt + 1, response.content[:100],
                    )
                    continue
                try:
                    return Action(**data)  # type: ignore[arg-type]
                except (ValidationError, TypeError, ValueError) as e:
                    last_error = f"invalid action: {e}"
                    logger.warning(
                        "LLM returned invalid action (attempt %d/3): %s",
                        attempt + 1, e,
                    )
                    continue
            return None
        finally:
            ctx.current_screenshot = None

    def _validate(self, action: Action) -> GuardResult:
        return self._guard.check(action)

    async def _execute(self, action: Action) -> ActionResult:
        return await self._executor.execute(
            action, timeout=self._config.step_timeout_seconds,
        )

    def format_result(self, result: PlanResult) -> str:
        status = "SUCCESS" if result.success else "FAILED"
        lines = [
            f"{'=' * 50}",
            f" Task: {result.task}",
            f" Status: {status} ({result.final_state})",
            f" Steps: {result.steps_completed}",
            f" Duration: {result.total_duration_ms / 1000:.1f}s",
        ]
        if result.error:
            lines.append(f" Error: {result.error}")
        if result.context and result.context.steps:
            lines.append("\n Steps history:")
            for step in result.context.steps[-10:]:
                status_icon = "+" if step.result.success else "-"
                params = json.dumps(step.action.params, ensure_ascii=False)
                lines.append(
                    f"  [{status_icon}] Step {step.step_number}: "
                    f"{step.action.action}({params})"
                )
                if step.error:
                    lines.append(f"       Error: {step.error}")
        lines.append(f"{'=' * 50}")
        return "\n".join(lines)


def _extract_json(text: str) -> dict[str, object] | None:
    text = text.strip()
    start = text.find("{")
    end = text.rfind("}")
    if start >= 0 and end > start:
        try:
            result = json.loads(text[start:end + 1])
        except json.JSONDecodeError:
            return None
        if isinstance(result, dict):
            return cast(dict[str, object], result)
    return None
