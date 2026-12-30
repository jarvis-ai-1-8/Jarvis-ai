#!/bin/zsh
set -eu
cd "${0:A:h}"
export PATH="$HOME/.local/bin:$HOME/Library/Android/sdk/platform-tools:/opt/homebrew/bin:$PATH"
if ! adb get-state >/dev/null 2>&1; then
  echo "Connect one authorized Android phone over USB or Wireless Debugging first."
  exit 1
fi
if [[ -z "${SKYDIVE_MCP_TOKEN:-}" && ! -s "${SKYDIVE_TOKEN_FILE:-$HOME/.skydive_token}" ]]; then
  read -rs 'SKYDIVE_MCP_TOKEN?Paste your DeepDive MCP token locally (hidden): '
  echo
  export SKYDIVE_MCP_TOKEN
fi
exec python3 antigem_live_listener.py "$@"
