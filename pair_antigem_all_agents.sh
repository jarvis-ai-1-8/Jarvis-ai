#!/usr/bin/env sh
# 1-Tap Universal Pairing Script for Skydive 3.0 Jarvis MCP -> AntiGem (Phone & PC)
# Run inside AntiGem's built-in Linux terminal (ai.antigem / ai.antidev) or on PC (with adb forward tcp:8789 tcp:8789).
set -e

SKYDIVE_URL="${SKYDIVE_URL:-http://127.0.0.1:8789/mcp}"
SKYDIVE_HEALTH_URL="${SKYDIVE_URL%/mcp}/health"
SKYDIVE_TOKEN="${1:-${SKYDIVE_TOKEN:-}}"

if [ -z "$SKYDIVE_TOKEN" ]; then
  echo "Usage: ./pair_antigem_all_agents.sh <sk_bearer_token_from_skydive_app>"
  exit 1
fi

echo "🔗 Pairing Skydive 3.0 Jarvis ($SKYDIVE_URL) across all AntiGem agents..."

# 1. Antigravity (agy)
mkdir -p "$HOME/.gemini/config"
if command -v agy >/dev/null 2>&1; then
  agy mcp add --header "Authorization: Bearer $SKYDIVE_TOKEN" skydive "$SKYDIVE_URL" 2>/dev/null || true
  echo "  [OK] Antigravity (agy) registered"
fi

# 2. Claude Code (mandatory type=http)
if command -v claude >/dev/null 2>&1; then
  claude mcp remove -s user skydive >/dev/null 2>&1 || true
  claude mcp add -s user --transport http skydive "$SKYDIVE_URL" --header "Authorization: Bearer $SKYDIVE_TOKEN" || true
  echo "  [OK] Claude Code registered (type=http)"
fi

# 3. OpenCode (type=remote, oauth=false)
if command -v opencode >/dev/null 2>&1; then
  opencode mcp add skydive --url "$SKYDIVE_URL" --header "Authorization=Bearer $SKYDIVE_TOKEN" 2>/dev/null || true
  echo "  [OK] OpenCode registered"
fi

# 4. Codex (~/.codex/config.toml direct block because codex mcp add has no static --header flag)
mkdir -p "$HOME/.codex"
CODEX_CFG="$HOME/.codex/config.toml"
if [ -f "$CODEX_CFG" ]; then
  awk '/^\[mcp_servers\.skydive\]/{skip=1; next} /^\[/{skip=0} !skip' "$CODEX_CFG" > "$CODEX_CFG.tmp" && mv "$CODEX_CFG.tmp" "$CODEX_CFG"
fi
printf '\n[mcp_servers.skydive]\nurl = "%s"\nenabled = true\nhttp_headers = { "Authorization" = "Bearer %s" }\n' "$SKYDIVE_URL" "$SKYDIVE_TOKEN" >> "$CODEX_CFG"
echo "  [OK] Codex config.toml updated"

# 5. DeepSeek Harness (dsh) snippet output
mkdir -p "$HOME/.dsh"
cat > "$HOME/.dsh/skydive-mcp-snippet.yml" <<EOF
- id: mcp-skydive
  name: '@deepseek-ai/dsh-mcp-client'
  config:
    serverName: skydive
    transport: streamable-http
    url: $SKYDIVE_URL
    headers:
      Authorization: 'Bearer $SKYDIVE_TOKEN'
EOF
echo "  [OK] DeepSeek Harness snippet written to ~/.dsh/skydive-mcp-snippet.yml"

echo "✅ Done! Checking Skydive health endpoint..."
curl -sS -H "Authorization: Bearer $SKYDIVE_TOKEN" "$SKYDIVE_HEALTH_URL" || echo "Note: Open Skydive on your phone (or run 'adb forward tcp:8789 tcp:8789' on PC) to reach $SKYDIVE_HEALTH_URL."
echo ""
