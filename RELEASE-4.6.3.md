# Jarvis AI `v4.6.3` (`versionCode = 70`)

## Assets
- **`Jarvis-AI-v4.6.3.apk`** (`10.65 MB`, `11,171,171` bytes)
  - Package: `ai.skydive.agent`
  - Min / Target SDK: Android 8.0 (`26`) / Android 16 (`36`)
  - ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` (16 KB page-size aligned)
  - SHA-256: `ce764813d14822341522eaae5120e9e3a4056025deeb5d6246e2521cd474ef36`
  - Signing: Local Android debug certificate (v2 scheme). Rebuild with `SKYDIVE_KEYSTORE_*` env vars before distributing permanent public updates.
- **`Jarvis-AI-Thumbnail.png`** (`1200×1200`)

## What's New in `v4.6.3`
- **Permission UX & Android 13–16 Restricted Settings helper:**
  - Added `3-Step Unlock` link directly under **Screen Control** on the Permissions screen.
  - Listed **Screen Control (Accessibility)** above **Restricted Setting Help (Android 13+)** in Settings → Permissions.
  - Changed the dialog's primary button to **1. Open Screen Control** so users trigger Android's `"Restricted setting"` popup first (Android hides `⋮ → Allow restricted settings` until triggered once), and added the Oppo/Realme/OnePlus path.
  - Routed Automation Studio restricted-permission hints (`Screen Control`, `Notification Access`, etc.) directly to the 3-step unlock wizard.
  - Fixed permanently-denied runtime permissions (`Microphone`, `Notifications`, `Contacts`, `Phone Calls`, `Direct SMS`) to open **App info → Permissions** with a toast instead of silently doing nothing.
  - Added Android 14+ Selected Photos Access (`READ_MEDIA_VISUAL_USER_SELECTED`).
  - Updated stale APK filename text in the unlock dialog.

## Previous Highlights (`v4.6.0`–`v4.6.2`)
- **3×–5× faster screen taps & replies:** Reused freshly captured Accessibility tree inside `tapPointVerified`, `32ms` tap stroke, `95ms` click deadline, `18/35ms` `ScreenVoice` retry waits, `45ms` live-result reply wait.
- **6 Blender 4.5.17 LTS (Cycles + AgX) 3D companions:** `aura`, `winged_visor`, `aero`, `nova`, `lumi`, `pulse` with `256×256` animation loops + `512×512` HD stills for ALL states and calm mouth-only RMS equalizer during speech.
- **Universal zero-hardcoding voice tap:** Pure linguistic matching (`CrossScriptMatcher` consonant skeleton + 1-edit phonetic tolerance + Damerau-Levenshtein), strict tie rejection.
- **Gemini Live Audio stability:** `16s` turn-stall watchdog, `HTTP 429` model fallback, reliable `clientContent(turnComplete = true)`, last-6-turn memory restore, zero `MediaPlayer`/`AudioTrack`/`TextToSpeech` overlap, SQLite WAL + secret-blocking regex fix.

## Verification
- `testSideloadDebugUnitTest`: **57 suites, 322 tests, 0 failures, 0 errors, 0 skipped**
- `testSideloadReleaseUnitTest`: **57 suites, 322 tests, 0 failures, 0 errors, 0 skipped**
- `lintVitalSideloadRelease` + `minifySideloadReleaseWithR8` + `assembleSideloadRelease`: **BUILD SUCCESSFUL**
- `zipalign -c -P 16 -v 4`: **Verification successful**

## Important Install Notes (Android 13–16 & Play Protect)
- **Play Protect Enhanced Fraud Protection:** Any APK installed from Telegram, WhatsApp, a browser, or Files declaring `AccessibilityService`, `NotificationListenerService`, or `RECEIVE_SMS`/`READ_SMS` is hard-blocked (`"App blocked to protect your device"`). End all active phone/VoIP calls **and** stop Jarvis AI Live Voice (until the green mic dot disappears), temporarily turn off **Play Store → Play Protect → Scan apps with Play Protect**, install `Jarvis-AI-v4.6.3.apk`, then turn Play Protect back ON if desired.
- **Restricted Settings (`⋮` missing):** Open **Settings → Accessibility → JARVIS AI Screen Control**, tap the switch once → tap **OK** → open **App info → `⋮` → Allow restricted settings** → go back and turn ON. (If an Android 15/16 build hides `⋮` entirely, install via **SAI / APKMirror Installer** or `adb install -r Jarvis-AI-v4.6.3.apk`.)
- **Zero-block alternative:** Build `./gradlew assembleVoiceLiteRelease` for a voice-only APK without Accessibility, Notification Reader, or SMS permissions.
