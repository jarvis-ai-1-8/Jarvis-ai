# Jarvis AI `v4.7.0` (`versionCode = 71`)

## Assets
- **`Jarvis-AI-v4.7.0.apk`** (`10.64 MB`, `11,154,255` bytes)
  - Package: `ai.skydive.agent`
  - Min / Target SDK: Android 8.0 (`26`) / Android 16 (`36`)
  - ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` (16 KB page-size aligned)
  - SHA-256: `e2caa1f0fc4ce4b1ac2b945aa349e96de1772362b089cb66aa10c71c7394bad0`
  - Signing: Same certificate as `v4.6.3` — existing `v4.6.3` users can update directly in-place without uninstalling.
- **`Jarvis-AI-Thumbnail.png`** (`1200×1200`)

## What's New in `v4.7.0`
- **Fixed Screen Control (Accessibility) enabling bugs on Android 12–16:**
  - Fixed `SkydiveAccessibilityService` in `app/src/sideload/AndroidManifest.xml` from `android:exported="false"` to **`android:exported="true"`** + `android:enabled="true"` (protected by system-only `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`), matching Android 12–16 requirements so all OEM ROMs (Samsung, Xiaomi/HyperOS, Oppo/Realme, OnePlus, Vivo, Pixel) reliably bind to Screen Control.
  - **Auto-hides Floating Overlay during Settings:** `PermissionChecker.openAccessibilitySettings()` and `openAppInfoSettings()` now stop `OverlayService` before opening Android Settings so no floating overlay window can trigger Android's tapjacking protection or block tapping the Accessibility switch.
  - **Direct deep-link + `FLAG_ACTIVITY_CLEAR_TASK`:** Passes `:settings:fragment_args_key` + `FLAG_ACTIVITY_CLEAR_TASK` on Accessibility, App Info, and Overlay intents so switching between Accessibility Settings and App Info never gets stuck on the previous Settings page.
  - **Smart Restricted Settings auto-helper (Android 13–16):** If a user taps Screen Control and returns with it still OFF, Jarvis AI automatically pops the step-by-step unlock guide (matching both Android 13–14 `"Restricted setting"` and Android 15–16 `"App was denied access"`, plus `APKMirror Installer / SAI` fallback when an OEM hides `⋮`).
- **Ultra-Simple 4-Permission Setup (Removed ALL High-Risk Clutter):**
  - **Removed** `CALL_PHONE`, `SEND_SMS`, `READ_CONTACTS`, `MANAGE_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `READ/WRITE_EXTERNAL_STORAGE`, `WRITE_SETTINGS`, `ACCESS_NOTIFICATION_POLICY` (DND), `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, and `SkydiveNotificationService` (`BIND_NOTIFICATION_LISTENER_SERVICE`) from the sideload manifest and UI.
  - **Only 4 simple permissions remain:**
    1. **Screen Control (Accessibility)**
    2. **Floating Overlay** (`SYSTEM_ALERT_WINDOW`)
    3. **Microphone** (`RECORD_AUDIO`)
    4. **Notifications** (`POST_NOTIFICATIONS`)
  - Calling and SMS continue to work safely via Android's built-in Dialer (`ACTION_DIAL`), Messages (`smsto:`), saved contacts, and zero-permission System Photo/Contact Pickers.
- **Built-In Update Checker (`AppUpdateChecker.kt`):**
  - Automatically checks `jarvis-ai-1-8/jarvis-ai-releases` (using existing `INTERNET` permission only — zero `REQUEST_INSTALL_PACKAGES`) and shows both an automatic startup **Update Available** dialog and a Home banner + **Settings → Permissions → Check Updates** button so every user receives future updates immediately.

## Verification
- **Unit Tests (`testSideloadDebugUnitTest`, `testSideloadReleaseUnitTest`, `testPlayStoreDebugUnitTest`):** **58 suites, 325/325 passed** (0 failures, 0 errors, 0 skipped)
- **Live Android 16 (`Pixel_9_API_36`) Sideload & Screen Control Verification:**
  - Real sideload install via Android 16 Files/PackageInstaller (`packageSource=3`): Verified `"App was denied access"` → `App Info → ⋮ → Allow restricted settings` → `JARVIS AI Screen Control` enabled & bound (`Bound services: JARVIS AI Screen Control`, `Crashed services: {}`).
  - Live `DeviceProbe` Module 1 (24 kHz audio playback across app launch): **PASS** (`frames=120000`, `maxObservedAdvanceGapMs=77`)
  - Live `DeviceProbe` Module 2 (window switch safety interlock across YouTube, Clock, Settings): **PASS** (`staleRejected=3`, `freshAccepted=3`)
  - Live `DeviceProbe` Module 3 (UI tree digest + cursor delivery): **PASS** (`digestOk=true`, `cursorDelivery=true`)
  - Live `DeviceProbe` Module 5 (25 non-degenerate tap stroke paths): **PASS** (`minStrokeLenPx=0.707`, `strokeDurationMs=32`, `elapsedMs=17`)
  - Live `DeviceProbe` Module 6 (mistake rule persistence reload): **PASS** (`prefsReload=true`)
  - Live `DeviceProbe` Module 7 (live Hindi voice-to-click `"Stopwatch पर क्लिक करो"`, `"Timer पर क्लिक करो"`, `"Clock पर क्लिक करो"` on Android 16 Clock): **PASS** (`selected=Stopwatch,Timer,Clock`, `elapsedMs=2937`)
- `lintVitalSideloadRelease` + `minifySideloadReleaseWithR8` + `assembleSideloadRelease`: **BUILD SUCCESSFUL**
- `zipalign -c -P 16 -v 4` + `apksigner verify`: **Verification successful** (same certificate as `v4.6.3`)
- `aapt2 dump permissions` & `xmltree`: Verified zero removed permissions, `SkydiveAccessibilityService` has `enabled=true` & `exported=true` with `BIND_ACCESSIBILITY_SERVICE`.
