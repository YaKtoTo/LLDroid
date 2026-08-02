#!/bin/bash
# Deploy LLDroid code to Android device via ADB

set -e

DEVICE_PATH="/data/data/com.termux/files/home/lldroid"

echo "=== LLDroid Deploy ==="
echo "Target: $DEVICE_PATH"

echo "[1/4] Syncing source files..."
adb shell mkdir -p "$DEVICE_PATH/src"
adb push src/ "$DEVICE_PATH/src/"

echo "[2/4] Syncing config files..."
adb push requirements.txt "$DEVICE_PATH/"
adb push pyproject.toml "$DEVICE_PATH/"

echo "[3/4] Installing Python dependencies..."
adb shell "cd $DEVICE_PATH && pip install -r requirements.txt"

echo "[4/4] Restarting agent..."
adb shell "cd $DEVICE_PATH && pkill -f 'python -m src.main' 2>/dev/null; echo 'Agent stopped'"
adb shell "cd $DEVICE_PATH && nohup python -m src.main > lldroid.log 2>&1 &"

echo "Deploy complete!"
