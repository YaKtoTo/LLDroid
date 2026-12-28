#!/usr/bin/env python3
"""Quick E2E test — run agent with MockEnvironment + DeepSeek."""

import asyncio

from src.config import Config
from src.environment import ShellResult, create_environment
from src.executor import Executor
from src.guard import Guard
from src.llm_client import create_llm_client
from src.planner import Planner
from src.ui_parser import UIParser

HOME_XML = """<?xml version="1.0"?><hierarchy rotation="0" bounds="[0,0][1080,2400]">
<node index="0" text="Chrome" resource-id="" class="android.widget.TextView"
 package="com.android.launcher" content-desc="Chrome"
 clickable="true" enabled="true" focusable="true" bounds="[100,300][200,400]"/>
<node index="1" text="Settings" resource-id="" class="android.widget.TextView"
 package="com.android.launcher" content-desc="Settings"
 clickable="true" enabled="true" focusable="true" bounds="[300,300][400,400]"/>
</hierarchy>"""


async def main() -> None:
    config = Config.from_env()
    env = create_environment(config)
    llm = create_llm_client(config)
    executor = Executor(env)
    ui_parser = UIParser()
    guard = Guard(config.safety_mode)
    planner = Planner(config, env, llm, executor, ui_parser, guard)

    env.set_ui_dump(HOME_XML)
    env.mock_command(
        "adb shell input tap 150 350",
        ShellResult(stdout="", stderr="", returncode=0),
    )
    env.mock_command(
        "adb shell input tap 200 350",
        ShellResult(stdout="", stderr="", returncode=0),
    )
    env.mock_command(
        "adb shell monkey -p com.android.chrome -c android.intent.category.LAUNCHER 1",
        ShellResult(stdout="", stderr="", returncode=0),
    )

    result = await planner.run("Tap the Chrome icon")
    print(planner.format_result(result))
    if not getattr(result, "success", False):
        raise SystemExit(1)


if __name__ == "__main__":
    asyncio.run(main())
