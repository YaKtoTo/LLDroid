#!/bin/bash
# Device setup script — configure Android device for LLDroid agent

set -e

echo "=== LLDroid Device Setup ==="

# Check ADB connection
echo "[1/5] Checking ADB connection..."
adb devices

# Enable wireless debugging
echo "[2/5] Enabling TCP/IP debugging on port 5555..."
adb tcpip 5555

# Grant permissions to Termux:API if installed
echo "[3/5] Granting Termux:API permissions..."
adb shell pm grant com.termux.api android.permission.SEND_SMS 2>/dev/null || echo "  (Termux:API SMS permission — install Termux:API first)"
adb shell pm grant com.termux.api android.permission.ACCESS_FINE_LOCATION 2>/dev/null || echo "  (Termux:API location permission)"
adb shell pm grant com.termux.api android.permission.CALL_PHONE 2>/dev/null || echo "  (Termux:API phone permission)"

# Disable battery optimization for Termux
echo "[4/5] Disabling battery optimization for Termux..."
adb shell dumpsys deviceidle whitelist +com.termux 2>/dev/null || echo "  (may require root or ADB shell)"

echo "[5/5] Setup complete!"
echo ""
echo "Next steps:"
echo "  1. Open Termux on device"
echo "  2. Run: pkg install python git -y"
echo "  3. Clone repo: git clone <repo-url>"
echo "  4. Install deps: cd LLDroid && pip install -r requirements.txt"
echo "  5. Configure: cp .env.example .env && nano .env"
echo "  6. Run: python -m src.main"
