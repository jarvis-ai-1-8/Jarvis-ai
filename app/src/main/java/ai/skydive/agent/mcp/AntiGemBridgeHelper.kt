package ai.skydive.agent.mcp

import android.content.Context
import ai.skydive.agent.core.AgentPrefs

/**
 * Universal 1-Tap Pairing Generator for AntiGem (`ai.antigem` / `ai.antidev` on Android &
 * `antigem_for_pc`) and all 5 CLI Coding/Phone Agents:
 *   1. Antigravity (`agy` -> `~/.gemini/config/mcp_config.json`, `serverUrl`)
 *   2. Claude Code (`claude` -> `~/.claude.json`, mandatory `"type": "http"`)
 *   3. OpenCode (`opencode` -> `~/.config/opencode/opencode.json`, `"mcp"` + `"type": "remote", "oauth": false`)
 *   4. Codex (`codex` -> `~/.codex/config.toml`, `[mcp_servers.skydive]` + `http_headers`)
 *   5. DeepSeek Harness (`dsh` -> `@deepseek-ai/dsh-mcp-client` streamable-http YAML)
 *
 * Also provides Play-Store-safe optional USB/Wireless ADB port-forward helper commands
 * (`adb forward tcp:8789 tcp:8789`) without bundling any non-compliant hidden ADB exploit code.
 */
object AntiGemBridgeHelper {

    fun antigravityJson(url: String, token: String): String = """
{
  "mcpServers": {
    "skydive": {
      "serverUrl": "$url",
      "headers": {
        "Authorization": "Bearer $token"
      }
    }
  }
}
    """.trimIndent()

    fun claudeCodeJson(url: String, token: String): String = """
{
  "mcpServers": {
    "skydive": {
      "type": "http",
      "url": "$url",
      "headers": {
        "Authorization": "Bearer $token"
      }
    }
  }
}
    """.trimIndent()

    fun openCodeJson(url: String, token: String): String = """
{
  "${'$'}schema": "https://opencode.ai/config.json",
  "mcp": {
    "skydive": {
      "type": "remote",
      "url": "$url",
      "enabled": true,
      "oauth": false,
      "headers": {
        "Authorization": "Bearer $token"
      }
    }
  }
}
    """.trimIndent()

    fun codexToml(url: String, token: String): String = """
[mcp_servers.skydive]
url = "$url"
enabled = true
http_headers = { "Authorization" = "Bearer $token" }
    """.trimIndent()

    fun deepSeekHarnessYaml(url: String, token: String): String = """
- id: mcp-skydive
  name: '@deepseek-ai/dsh-mcp-client'
  config:
    serverName: skydive
    transport: streamable-http
    url: $url
    headers:
      Authorization: 'Bearer $token'
    """.trimIndent()

    /**
     * Generates a single copy-pasteable shell one-liner for AntiGem's built-in Android Linux
     * terminal (`/data/user/0/ai.antigem/files/home`) OR a connected PC terminal.
     * Registers Skydive across Antigravity (`agy`), Claude Code (`claude`), OpenCode (`opencode`),
     * and Codex (`codex`) in one shot!
     */
    fun oneTapPairAllAgentsScript(context: Context): String {
        val url = AgentPrefs.endpointUrl(context)
        val token = AgentPrefs.getOrCreateToken(context)
        return buildOneTapScript(url, token)
    }

    fun buildOneTapScript(url: String, token: String): String = """
#!/usr/bin/env sh
set -e
SKYDIVE_URL="$url"
SKYDIVE_TOKEN="$token"

echo "🔗 Pairing Skydive 3.0 Jarvis MCP (${'$'}SKYDIVE_URL) with AntiGem agents..."

# 1. Antigravity (agy)
mkdir -p "${'$'}HOME/.gemini/config"
if command -v agy >/dev/null 2>&1; then
  agy mcp add --header "Authorization: Bearer ${'$'}SKYDIVE_TOKEN" skydive "${'$'}SKYDIVE_URL" 2>/dev/null || true
fi

# 2. Claude Code (mandatory type=http)
if command -v claude >/dev/null 2>&1; then
  claude mcp remove -s user skydive >/dev/null 2>&1 || true
  claude mcp add -s user --transport http skydive "${'$'}SKYDIVE_URL" --header "Authorization: Bearer ${'$'}SKYDIVE_TOKEN" || true
fi

# 3. OpenCode (type=remote, oauth=false)
if command -v opencode >/dev/null 2>&1; then
  opencode mcp add skydive --url "${'$'}SKYDIVE_URL" --header "Authorization=Bearer ${'$'}SKYDIVE_TOKEN" 2>/dev/null || true
fi

# 4. Codex (~/.codex/config.toml direct block because codex mcp add lacks static --header)
mkdir -p "${'$'}HOME/.codex"
CODEX_CFG="${'$'}HOME/.codex/config.toml"
if [ -f "${'$'}CODEX_CFG" ]; then
  awk '/^\[mcp_servers\.skydive\]/{skip=1; next} /^\[/{skip=0} !skip' "${'$'}CODEX_CFG" > "${'$'}CODEX_CFG.tmp" && mv "${'$'}CODEX_CFG.tmp" "${'$'}CODEX_CFG"
fi
printf '\n[mcp_servers.skydive]\nurl = "%s"\nenabled = true\nhttp_headers = { "Authorization" = "Bearer %s" }\n' "${'$'}SKYDIVE_URL" "${'$'}SKYDIVE_TOKEN" >> "${'$'}CODEX_CFG"

echo "✅ Skydive paired! Verify with: curl -sS -H 'Authorization: Bearer ${'$'}SKYDIVE_TOKEN' ${'$'}{SKYDIVE_URL%/mcp}/health"
    """.trimIndent()

    fun pcAdbBridgeCommand(port: Int = AgentPrefs.DEFAULT_PORT): String =
        "adb forward tcp:$port tcp:$port && python3 antigem_live_listener.py"
}
