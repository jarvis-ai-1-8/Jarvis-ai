#!/usr/bin/env bash
# Optional one-time macOS autostart installer for the AntiGem <-> Skydive MCP listener.
# Once installed, whenever you log in or open AntiGem + connect your phone/emulator,
# Skydive connects 100% automatically with zero manual commands.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LISTENER="$(cd "$SCRIPT_DIR/.." && pwd)/antigem_live_listener.py"
PLIST="$HOME/Library/LaunchAgents/ai.skydive.antigem-listener.plist"
PYTHON_BIN="$(command -v python3)"

if [[ ! -f "$LISTENER" ]]; then
  echo "Listener not found at $LISTENER" >&2
  exit 1
fi

mkdir -p "$HOME/Library/LaunchAgents"
cat > "$PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>ai.skydive.antigem-listener</string>
  <key>ProgramArguments</key>
  <array>
    <string>${PYTHON_BIN}</string>
    <string>-u</string>
    <string>${LISTENER}</string>
  </array>
  <key>EnvironmentVariables</key>
  <dict>
    <key>PATH</key>
    <string>/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:${HOME}/.local/bin:${HOME}/Library/Android/sdk/platform-tools</string>
  </dict>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>StandardOutPath</key>
  <string>/tmp/antigem_listener.log</string>
  <key>StandardErrorPath</key>
  <string>/tmp/antigem_listener.log</string>
</dict>
</plist>
EOF

launchctl unload "$PLIST" 2>/dev/null || true
launchctl load "$PLIST"
echo "Installed & started ai.skydive.antigem-listener!"
echo "Logs: /tmp/antigem_listener.log"
