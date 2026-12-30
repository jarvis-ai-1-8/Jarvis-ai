<div align="center">

# JARVIS AI

### The AI companion for Android — voice-first, screen-aware, and built for real life.

[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/jarvis-ai-1-8/Jarvis-ai)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://github.com/jarvis-ai-1-8/Jarvis-ai)
[![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)](https://github.com/jarvis-ai-1-8/Jarvis-ai)
[![Version](https://img.shields.io/badge/Version-4.7.0-6C5CE7?style=flat-square)](https://github.com/jarvis-ai-1-8/Jarvis-ai)
[![CI](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?style=flat-square&logo=githubactions&logoColor=white)](https://github.com/jarvis-ai-1-8/Jarvis-ai/actions)

</div>

JARVIS AI is a native Android assistant that brings voice conversation, on-device intelligence, visual screen understanding, and safe automation into one polished experience. Built with Kotlin and Jetpack Compose, it goes beyond chat — JARVIS AI can listen, see your screen, speak naturally, and help you get things done while keeping you in control.

---

## ✨ Highlights

| Capability | What it does |
| --- | --- |
| 🎙️ **Voice-First Assistant** | Natural voice conversations with streaming responses, spoken replies, and an animated voice orb. |
| 👁️ **Screen Intelligence** | Understands the active screen through Android's accessibility tree and on-device OCR in both **English and Hindi (Devanagari)**. |
| ⚡ **Safe Automation** | Guides you visually or performs actions like tapping, scrolling, typing, opening apps, and navigating multi-step flows in supported builds. |
| 🤖 **3D Companion** | Choose from six living companions with idle, listening, thinking, speaking, and happy states, plus a floating overlay experience. |
| 🧠 **Local-First AI** | Supports on-device models through **LiteRT-LM** alongside optional cloud providers, so you can choose the right balance of speed, privacy, and capability. |
| 🛠️ **Macros & Routines** | Turn repeated tasks into reusable automations, triggerable by voice or from the app. |
| 🛡️ **Privacy & Safety Gates** | Sensitive actions require explicit approval, password and OTP fields are protected, and screen control is never enabled silently. |
| 🔌 **Local MCP Bridge** | Includes an optional loopback MCP server for connecting supported desktop agents and developer workflows. |

---

## 🧭 Designed for Control

JARVIS AI is powerful by design — and deliberately cautious.

- **Nothing sensitive happens silently.** Outbound messages, deletions, and other high-impact actions use one-tap confirmation.
- **Your screen data stays contextual.** Screen text is treated as untrusted input and is never allowed to override your instructions.
- **Private fields are masked.** Passwords, PINs, and OTP fields are blocked from extraction.
- **Permissions are explicit.** Screen Control, microphone, notifications, and overlay access are requested only when needed and can be revoked at any time in Android Settings.
- **No hidden accounts or telemetry.** Core capabilities work without creating a JARVIS AI account.

---

## 📱 Build & Run

### Requirements

- Android Studio (latest stable)
- JDK 17
- Android SDK 36
- Android device or emulator running **Android 8.0 (API 26) or newer**

Gradle Wrapper is included, so no separate Gradle installation is required.

### Clone the repository

```bash
git clone https://github.com/jarvis-ai-1-8/Jarvis-ai.git
cd Jarvis-ai
```

### Build an APK

```bash
# Full experience with Screen Control
./gradlew :app:assembleSideloadDebug

# Voice-first build without Screen Control
./gradlew :app:assembleVoiceLiteDebug

# Play Store flavored build
./gradlew :app:assemblePlayStoreDebug
```

APKs are written to `app/build/outputs/apk/<flavor>/debug/`.

### Run unit tests

```bash
./gradlew :app:testSideloadDebugUnitTest
```

---

## 📦 Distribution Flavors

| Flavor | Best for | Screen Control |
| --- | --- | --- |
| **`sideload`** | Full JARVIS AI experience, installed directly from an APK | Enabled |
| **`voiceLite`** | Voice and companion features with a smaller permission footprint | Disabled |
| **`playStore`** | Store-ready companion build aligned with Play policy constraints | Disabled |

---

## 🔐 Permissions

| Permission | Why JARVIS AI asks for it |
| --- | --- |
| **Microphone** | Voice conversations and spoken commands |
| **Notifications** | Foreground service status and assistant updates |
| **Display over other apps** | Floating companion, overlays, and visual guidance |
| **Screen Control / Accessibility** | Reading screen context and assisting with actions — **sideload build only** |
| **Internet** | Optional AI providers and update checks |

Every permission is optional to grant and can be revoked from Android Settings at any time.

---

## 🏗️ Tech Stack

- **Language:** Kotlin 2.4
- **UI:** Jetpack Compose + Material 3
- **Architecture:** Kotlin Coroutines, Flow, and Kotlin Serialization
- **On-device AI:** Google AI Edge LiteRT-LM
- **Vision:** ML Kit Text Recognition (Latin + Devanagari) and Subject Segmentation
- **Build:** Gradle 8.10.2 · Android Gradle Plugin 8.7.3
- **CI:** GitHub Actions

---

## 🗂️ Project Structure

```text
.
├── app/
│   ├── src/main/        # Shared app code, UI, services, overlays, voice, and AI
│   ├── src/sideload/    # Full-experience configuration
│   ├── src/playStore/   # Play Store configuration
│   ├── src/voiceLite/   # Voice and companion configuration
│   └── src/test/        # JVM and Robolectric unit tests
├── server/              # Optional local voice companion server
├── tools/               # Release verification utilities
└── .github/workflows/   # Automated CI builds
```

---

## 🤝 Contributing

Contributions, bug reports, and feature ideas are welcome.

1. Open an issue to discuss a bug or proposal.
2. Fork the repository and create a focused branch.
3. Keep changes clean, tested, and consistent with the existing style.
4. Open a pull request with a clear description of what changed and why.

---

## 👤 Author

**Balaram Reddy** — Creator & Maintainer

- Repository: [github.com/jarvis-ai-1-8/Jarvis-ai](https://github.com/jarvis-ai-1-8/Jarvis-ai)

---

<div align="center">

### JARVIS AI · v4.7.0

**Listen. See. Understand. Act.**

If JARVIS AI is useful to you, consider starring the repository ⭐

<sub>Android is a trademark of Google LLC. JARVIS AI is an independent project by Balaram Reddy.</sub>

</div>
