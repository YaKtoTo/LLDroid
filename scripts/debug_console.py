#!/usr/bin/env python3
"""Human-in-the-loop debug console — control the agent manually from PC."""

import asyncio
import json
import sys
import os

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from src.config import Config
from src.env_pcadb import PCADBEnvironment
from src.executor import Action, Executor
from src.ui_parser import UIParser


async def main() -> None:
    config = Config.from_env()
    config.safety_mode = "permissive"
    env = PCADBEnvironment()
    executor = Executor(env)
    parser = UIParser()

    print("=" * 55)
    print("LLDroid Human-in-the-Loop Debug Console")
    print("Commands: tap X Y | swipe X1 Y1 X2 Y2 | text STR")
    print("          home | back | launch PKG | ui | ss | quit")
    print("=" * 55)

    while True:
        try:
            cmd = input("\n> ").strip()
        except (EOFError, KeyboardInterrupt):
            break

        if not cmd:
            continue
        if cmd == "quit":
            break

        parts = cmd.split(maxsplit=2)

        if cmd == "ui":
            xml = env.get_ui_dump()
            screen = parser.parse_dump(xml)
            interactive = [
                e for e in screen.elements
                if e.clickable or e.text or e.content_desc
            ]
            print(f"App: {screen.package} | {len(interactive)} interactive elements:")
            for e in interactive:
                label = e.text or e.content_desc or e.class_name.split(".")[-1]
                print(
                    f"  [{e.index}] {label[:40]:40s} "
                    f"center=({e.center[0]:4d},{e.center[1]:4d}) "
                    f"clickable={e.clickable}"
                )
        elif cmd == "ss":
            data = env.get_screenshot()
            path = "debug_screenshot.png"
            with open(path, "wb") as f:
                f.write(data)
            print(f"Screenshot saved to {path} ({len(data)} bytes)")
        elif cmd == "home":
            await executor.press_key("HOME")
            result = await action_result(executor, "press_key", "HOME")
            print(result)
        elif cmd == "back":
            await executor.press_key("BACK")
            result = await action_result(executor, "press_key", "BACK")
            print(result)
        elif parts[0] == "launch" and len(parts) >= 2:
            await executor.launch_app(parts[1])
            print(f"Launched {parts[1]}")
        elif parts[0] == "tap" and len(parts) >= 3:
            x, y = int(parts[1]), int(parts[2])
            await executor.tap(x, y)
            print(f"Tapped ({x}, {y})")
        elif parts[0] == "swipe" and len(parts) >= 5:
            x1, y1, x2, y2 = int(parts[1]), int(parts[2]), int(parts[3]), int(parts[4])
            await executor.swipe(x1, y1, x2, y2)
            print(f"Swiped ({x1},{y1}) -> ({x2},{y2})")
        elif parts[0] == "text" and len(parts) >= 2:
            await executor.input_text(parts[1])
            print(f"Typed: {parts[1]}")
        else:
            print("Unknown command. Use: tap/swipe/text/home/back/launch/ui/ss/quit")


async def action_result(executor: Executor, action: str, param: str) -> str:
    result = await executor.execute(
        Action(action=action, params={"key": param}),
    )
    return f"{action}({param}) -> {'OK' if result.success else f'FAIL: {result.error}'}"


if __name__ == "__main__":
    asyncio.run(main())
