#!/data/data/com.termux/files/usr/bin/bash
# LLDroid — start the agent server in Termux

cd ~/lldroid || { echo "Clone repo first: git clone https://github.com/YaKtoTo/LLDroid ~/lldroid"; exit 1; }

echo "Starting LLDroid agent server..."
python -m src.main --server --port 8765 --env termux
