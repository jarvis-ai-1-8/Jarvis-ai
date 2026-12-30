# Skydive Android Agent — Changelog

## v3.0.0 — Jarvis Edition: Streaming Hybrid Brain, 3-Pass Visual Ink, Cross-Script EN/HI Grounding & Play-Store-Safe 64-Bit Build

### Backend Architecture Upgrades
1. **Real-Time Streaming Hybrid Jarvis Brain (`HybridJarvisBrain.kt`, `LineDslStreamParser.kt`)**:
   - Zero hardcoded robotic greetings: connects directly over SSE (`stream = true`) to **Google AI Studio Free Tier**, **OpenRouter Free Router (`openrouter/free`, 28+ models)**, **Groq Free Tier**, or **Local On-Device / Same-Phone AntiGem / Ollama (`127.0.0.1:11434`)** at `$0` subscription cost.
   - Incremental **Streaming Line-DSL** (`SAY`, `OPEN`, `TAP_TEXT`, `TAP_NORM`, `TYPE`, `DRAW`, `SHOW_NUMBERS`, `READ_SCREEN`, `CONFIRM_SEND`, `DONE`) speaks sentence 1 in `<300ms` while executing multi-step navigation (e.g., messaging a friend on Facebook with 1-tap send confirmation, or opening an X/Twitter page, running `READ_SCREEN` + OCR, and summarizing the latest posts).
2. **`<0.3 ms` Cross-Script EN/HI/Hinglish Consonant-Skeleton Matcher & `snapRect` IoU Grounder (`CrossScriptMatcher.kt`)**:
   - Matches Devanagari and Hinglish queries (`"युवराज"`, `"स्काईडाइव"`) directly against Latin UI buttons (`"Yuvraj"`, `"Skydive"`) with schwa-deletion resilience, `0..1000` normalized coordinates (`tap_normalized`), and geometric IoU snapping onto interactive `AccessibilityNodeInfo` bounds.
3. **3-Pass Contrast-Safe Visual Ink & Cubic Bezier "SkyDrop" Companion (`OverlayService.kt`)**:
   - Full-screen click-through canvas rendering 3-pass strokes (`Outer Glow + Dark Contrast Halo + Vivid Core Stroke`), smooth cubic Bezier flight trails (`draw_visual_ink`), and numbered control badges `1..48` (`show_numbered_badges`), legible over both light and dark apps.
4. **Hardcoded Safety Floor, Password Masking & Taint Guard (`SafetyFloorAndTaintGuard.kt`)**:
   - Single-use on-device human approval tokens prevent LLM self-approval on outbound messages/deletions; masks password/PIN/OTP fields; wraps external screen text in `<untrusted_screen_data>` delimiters; sets `filterTouchesWhenObscured = true`.
5. **Universal 1-Tap AntiGem 5-Agent MCP Pairing (`McpServer.kt`, `AntiGemBridgeHelper.kt`, `pair_antigem_all_agents.sh`)**:
   - Supports MCP `2025-03-26`, `2025-06-18`, and `2025-11-25` protocol negotiation + `Mcp-Session-Id` headers across **Antigravity (`agy`)**, **Claude Code (`claude`)**, **OpenCode (`opencode`)**, **Codex (`codex`)**, and **DeepSeek Harness (`dsh`)** (76 MCP tools total).
6. **Google Play Store 2026 Compliance & 64-Bit (`arm64-v8a`) Readiness**:
   - Removed restricted `QUERY_ALL_PACKAGES` and `MANAGE_EXTERNAL_STORAGE` permissions in favor of explicit `<queries>` + scoped media APIs; added standalone in-app **Prominent Accessibility Disclosure** dialog; enabled `extractNativeLibs="false"` + `useLegacyPackaging = false` for Android 15+ 16 KB page-size alignment.
7. **Simple 2-Option Human UI with Light & Dark Mode (`SkydiveTheme.kt`, `SkydiveScreens.kt`)**:
   - Crisp Ivory Light & Obsidian Jade Dark modes with 1-tap header toggle and exactly two effortless operating options: **`Visual Guide`** (*Show & highlight*) and **`Smooth Assist`** (*Gentle & safe*).

## v2.0.0 — Reliability Overhaul & Zero-Cost Agent Expansion

### Bug Fixes
1. **Emergency Stop-Phrase Hijack Fixed (`SmartLocalBrain.kt`, `VoiceAssistantEngine.kt`, `antigem_live_listener.py`)**:
   - Replaced greedy prefix/suffix matching on `"stop"`, `"pause"`, and `"band karo"` with exact agent-stop phrase matching (`EXACT_STOP_PHRASES`), so commands like `"stop music"`, `"pause music"`, `"stop skipping ads"`, `"Chrome band karo"`, and `"YouTube band karo"` execute normally instead of locking Skydive into `PAUSE` mode.
2. **Volume & Brightness Argument Mismatch Fixed (`PhoneAgentBackend.kt`)**:
   - `set_volume` and `set_brightness` now accept both `level` and `percent` (`optNullableInt("level") ?: optNullableInt("percent")`), fixing the bug where `"mute"` (`{"percent": 0}`) or `"volume 30%"` left `level = null` and defaulted `action` to `"up"`.
3. **Deterministic Media Play/Pause (`SystemSettingsHub.kt`, `PhoneAgentBackend.kt`)**:
   - Mapped `"play"` to `KEYCODE_MEDIA_PLAY`, `"pause"` to `KEYCODE_MEDIA_PAUSE`, and `"play_pause"` to `KEYCODE_MEDIA_PLAY_PAUSE`, and exposed `"play"` / `"pause"` in the `media_control` MCP JSON schema enum.
4. **Sensitive-Tool Confirmation Flow & Portable AntiGem Bridge (`antigem_live_listener.py`)**:
   - Replaced the hardcoded `/Users/toshbritech/.local/bin/agy` binary path with automatic binary discovery (`AGY_BIN`, `PATH`, `~/.local/bin/agy`) plus fallback brains (`GEMINI_API_KEY` REST and local `OLLAMA_MODEL`).
   - Replaced the unconditional Python-side `SENSITIVE_TOOLS` block with `CONFIRMATION_STAGED_TOOLS` (`confirmed=false`), allowing Android to pre-stage calls, WhatsApp messages, SMS, and file trash operations and display Skydive's native 1-tap `PendingConfirmation` bottom sheet.
5. **Voice Orb `THINKING` Watchdog & Background TTS Persistence (`VoiceAssistantEngine.kt`, `McpService.kt`, `MainActivity.kt`)**:
   - Replaced the race-prone `hasPendingMessage(id)` check with monotonic `McpState.currentReplySeq()` tracking and a 26-second timeout watchdog so the voice orb never hangs in `THINKING`.
   - Added a background `AndroidTtsProvider` fallback in `McpService` so spoken agent replies continue working even after `MainActivity` leaves the foreground.
6. **Offline Intent Ordering, System Panels, Permissions UI & Android 14/15 Hardening**:
   - Fixed intent precedence in `SmartLocalBrain` so `"battery settings"` opens Battery Settings instead of reading battery %, and `"wifi status"` / `"is wifi connected"` reports live Wi-Fi status instead of opening the panel.
   - Wired missing system panels (`battery`, `display`, `storage`, `nfc`, `developer`, `location`) and added missing permission cards (`Do Not Disturb Policy`, `Direct SMS`, `Live Notification Reader`) to `PermissionsScreen`.
   - Added adaptive launcher icons (`@mipmap/ic_launcher`, `@mipmap/ic_launcher_round`) and notification vector icon (`@drawable/ic_skydive_notif`), guarded deprecated `AccessibilityNodeInfo.recycle()` on API 34+, wrapped foreground-service starts safely, and fixed the `AndroidTtsProvider.splitIntoChunks` unit test assertion in `McpBackendVerificationTest.kt`.

### New Zero-Cost (`$0`) v2.0 Features
- **Floating HUD Quick-Action Drawer (`OverlayService.kt`)**: Tapping the floating Skydive pill over any app expands a translucent quick-action bar (`Voice`, `OCR Screen`, `Skip Ad`, `Torch`, `Open App`).
- **On-Device Macro & Routine Studio (`MacroHub.kt`, `Macros` Tab, MCP Tools)**: Built-in + user-created multi-step routines (`Morning Briefing`, `Cinema Mode`, `Focus Mode`, `Sleep Mode`) triggerable offline by voice/chat, from the new 5th `Macros` tab, or via `list_macros`, `run_macro`, `save_macro`, and `delete_macro`.
- **Offline Bilingual Screen & Image OCR (`ImageToolsHub.kt`)**: On-device Google ML Kit Text Recognition v2 supporting both **Latin** and **Devanagari (Hindi/Nepali/Marathi)** scripts via `extract_screen_text` and `ocr_image`, with optional one-step clipboard copy.
- **Hardware Flashlight, Native Timers & Alarms (`SystemSettingsHub.kt`)**: Instant camera torch control with live `TorchCallback` state tracking (`set_flashlight`), plus `AlarmClock` countdown timers (`set_timer`) and daily/one-shot alarms (`set_alarm`).
- **Multi-Touch Gestures, Screen Waiters & Deep-Link Launcher (`SkydiveAccessibilityService.kt`, `PhoneAgentBackend.kt`)**: Added `long_press`, `double_tap`, two-finger `pinch_zoom`, `wait_for_text`, `open_url`, and automatic clipboard-paste fallback inside `type_text` for stubborn WebView/Compose inputs.
- **Live Notification Reader (`SkydiveNotificationService.kt`)**: Opt-in `NotificationListenerService` powering `get_notifications` (with app filtering and clearable notification dismissal) and offline `"read my notifications"` voice summaries.
- **Live Device Telemetry Strip (`SkydiveScreens.kt`)**: Real-time Battery %, Wi-Fi, Torch, Auto-Skip Ads, and Notification Reader pills on the Home screen.
- **Multi-Brain `antigem_live_listener.py` v6.0**: Supports `agy` CLI, Gemini REST API (`GEMINI_API_KEY`), local Ollama (`OLLAMA_MODEL`), and Wireless ADB (`--adb-target IP:PORT`).
