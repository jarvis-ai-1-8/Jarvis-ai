#!/usr/bin/env bash
# =============================================================================
# Skydive v2.0 MCP End-to-End Verification Script (curl + HTTP/1.1 Keep-Alive)
# =============================================================================
set -u

TOKEN="${1:-${SKYDIVE_TOKEN:-}}"
MCP_URL="${MCP_URL:-http://127.0.0.1:8789/mcp}"
BASE_URL="${MCP_URL%/mcp}"

now_ms() {
  local raw
  raw="$(date +%s%3N 2>/dev/null || true)"
  if [[ "$raw" =~ ^[0-9]+$ ]]; then
    echo "$raw"
  else
    python3 -c 'import time; print(int(time.time()*1000))'
  fi
}

if [[ -z "$TOKEN" ]]; then
  echo "Usage: $0 <BEARER_TOKEN>"
  echo "Tip: Copy the token from Skydive -> Settings -> View setup details."
  exit 1
fi

PASS=0
FAIL=0

record() {
  local name="$1"
  local ok="$2"
  local latency="$3"
  local note="$4"
  if [[ "$ok" == "1" ]]; then
    PASS=$((PASS + 1))
    printf "[PASS] %-38s | %5s ms | %s\n" "$name" "$latency" "$note"
  else
    FAIL=$((FAIL + 1))
    printf "[FAIL] %-38s | %5s ms | %s\n" "$name" "$latency" "$note"
  fi
}

http_check() {
  local name="$1"
  local method="$2"
  local url="$3"
  local expected_code="$4"
  shift 4
  local hdr_file body_file
  hdr_file="$(mktemp)"
  body_file="$(mktemp)"
  local t0 t1 ms code
  t0="$(now_ms)"
  code="$(curl -sS -X "$method" -D "$hdr_file" -o "$body_file" -w "%{http_code}" "$@" "$url" || echo 000)"
  t1="$(now_ms)"
  ms=$((t1 - t0))
  local lat_hdr
  lat_hdr="$(grep -i '^X-Skydive-Latency-Ms:' "$hdr_file" | awk '{print $2}' | tr -d '\r')"
  if [[ "$code" == "$expected_code" ]]; then
    record "$name" 1 "$ms" "HTTP $code (X-Skydive-Latency-Ms=${lat_hdr:-none})"
  else
    record "$name" 0 "$ms" "Expected HTTP $expected_code, got $code: $(head -c 120 "$body_file")"
  fi
  rm -f "$hdr_file" "$body_file"
}

rpc_check() {
  local name="$1"
  local body="$2"
  local must_contain="$3"
  local hdr_file body_file
  hdr_file="$(mktemp)"
  body_file="$(mktemp)"
  local t0 t1 ms code
  t0="$(now_ms)"
  code="$(curl -sS -X POST -D "$hdr_file" -o "$body_file" -w "%{http_code}" \
    -H "Authorization: Bearer $TOKEN" \
    -H "Content-Type: application/json" \
    -d "$body" "$MCP_URL" || echo 000)"
  t1="$(now_ms)"
  ms=$((t1 - t0))
  local resp
  resp="$(cat "$body_file")"
  local lat_hdr
  lat_hdr="$(grep -i '^X-Skydive-Latency-Ms:' "$hdr_file" | awk '{print $2}' | tr -d '\r')"
  if [[ "$code" == "200" && -n "$lat_hdr" && "$resp" == *"$must_contain"* ]]; then
    record "$name" 1 "$ms" "server=${lat_hdr}ms"
  else
    record "$name" 0 "$ms" "HTTP $code | missing '$must_contain' | $(echo "$resp" | head -c 140)"
  fi
  rm -f "$hdr_file" "$body_file"
}

echo "================================================================================"
echo " Skydive v2.0 MCP Live Endpoint Verification -> $MCP_URL"
echo "================================================================================"

http_check "OPTIONS /mcp (CORS)"            OPTIONS "$MCP_URL" 204 -H "Origin: http://localhost:3000"
http_check "401 Missing Bearer"             POST    "$MCP_URL" 401 -H "Content-Type: application/json" -d '{}'
http_check "403 Evil Origin"                POST    "$MCP_URL" 403 -H "Origin: https://evil.example" -H "Authorization: Bearer $TOKEN" -d '{}'
http_check "404 Unknown Path"               POST    "$BASE_URL/wrong" 404 -H "Authorization: Bearer $TOKEN"
http_check "405 GET /mcp"                   GET     "$MCP_URL" 405 -H "Authorization: Bearer $TOKEN"
http_check "202 notifications/initialized"  POST    "$MCP_URL" 202 -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'

rpc_check "initialize (2025-06-18)" '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}' '"protocolVersion":"2025-06-18"'
rpc_check "ping"                    '{"jsonrpc":"2.0","id":2,"method":"ping"}' '"result":{}'
rpc_check "tools/list (v2 tools)"   '{"jsonrpc":"2.0","id":3,"method":"tools/list"}' '"extract_screen_text"'
rpc_check "resources/list (macros)" '{"jsonrpc":"2.0","id":4,"method":"resources/list"}' 'skydive://macros'
rpc_check "resources/read macros"   '{"jsonrpc":"2.0","id":5,"method":"resources/read","params":{"uri":"skydive://macros"}}' 'Cinema Mode'
rpc_check "prompts/list"            '{"jsonrpc":"2.0","id":6,"method":"prompts/list"}' 'extract_and_translate_screen'

rpc_check "tool: get_status (3.0.0)"    '{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"get_status","arguments":{}}}' '"version":"3.0.0"'
rpc_check "tool: get_device_state"      '{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"get_device_state","arguments":{}}}' '"flashlight_on"'
rpc_check "tool: set_volume(percent)"   '{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"set_volume","arguments":{"action":"level"}}}' '"ok":true'
rpc_check "tool: list_macros"           '{"jsonrpc":"2.0","id":13,"method":"tools/call","params":{"name":"list_macros","arguments":{}}}' '"macros"'
rpc_check "tool: get_notifications"     '{"jsonrpc":"2.0","id":14,"method":"tools/call","params":{"name":"get_notifications","arguments":{}}}' '"ok":true'
rpc_check "tool: tap (risky gate)"      '{"jsonrpc":"2.0","id":15,"method":"tools/call","params":{"name":"tap","arguments":{"x":100,"y":100,"label":"Delete Everything"}}}' 'confirmation_required'
rpc_check "tool: path traversal block"  '{"jsonrpc":"2.0","id":16,"method":"tools/call","params":{"name":"read_text_file","arguments":{"path":"../../../../../../etc/passwd"}}}' '"isError":true'
rpc_check "tool: stop (kill-switch)"    '{"jsonrpc":"2.0","id":17,"method":"tools/call","params":{"name":"stop","arguments":{}}}' '"mode":"pause"'
rpc_check "tool: restore act mode"      '{"jsonrpc":"2.0","id":18,"method":"tools/call","params":{"name":"set_mode","arguments":{"mode":"act"}}}' '"mode":"act"'

echo "================================================================================"
echo " Summary: $PASS PASSED, $FAIL FAILED"
echo "================================================================================"
[[ "$FAIL" -eq 0 ]]
