# Nexus (PocketAgent)

An Android overlay assistant built with Kotlin and Jetpack Compose. It combines offline voice commands, local `.litertlm` LLM inference via LiteRT-LM, notification triage, and an optional bring-your-own-key cloud fallback.

## Features

- **Floating Overlay & Voice Control** — Tap the bubble to speak, double-tap or long-press to expand the command panel. Supports dragging with automatic edge snapping.
- **Offline Command Execution** — Built-in parser handles common tasks instantly without a network connection or loaded LLM (open apps, settings shortcuts, timers, alarms, flashlight, volume, notes, memory search, OTP lookup, scroll/navigation, screenshots).
- **On-Device Model Store** — Checks your phone's RAM, storage, and CPU architecture and lists direct Hugging Face `.litertlm` downloads sorted by compatibility. Supports resumable downloads, cancel/delete, progress/ETA, and automatic activation.
- **Local LLM Inference (LiteRT-LM)** — Runs downloaded or manually imported `.litertlm` models locally on GPU with automatic CPU fallback.
- **Risk-Gated Tool Executor** — Actions are grouped into three tiers:
  - *Tier 0*: Read-only (memory search, OTP lookup, device status, clipboard).
  - *Tier 1*: Reversible actions (open app, set timer/alarm, flashlight, scroll).
  - *Tier 2*: Requires explicit user confirmation in the overlay (UI taps, notification replies, screen lock).
- **Notification Listener & OTP Capture** — Keeps recent notifications and 4–8 digit verification codes in volatile memory only (OTPs expire after 15 minutes and are never written to disk).
- **Local Memory Vault** — Room database for saving and searching personal notes entirely on device.
- **Optional Cloud Fallback (BYOK)** — Supports Gemini and OpenAI API keys encrypted with Google Tink (`AES256_GCM`) and Android Keystore, with optional PII redaction before sending prompts.

## Tech Stack

- Kotlin, Jetpack Compose (Material 3)
- LiteRT-LM (`com.google.ai.edge.litertlm:litertlm-android`)
- OkHttp + `kotlinx.serialization`
- Room (local notes) & DataStore Preferences (settings)
- Google Tink + Android Keystore (encrypted API key storage)
- JUnit + `kotlinx-coroutines-test`

## Requirements

- Android 12+ (`minSdk = 31`, `targetSdk = 35`)
- JDK 17
- Android Studio (or Gradle CLI)
- 64-bit device recommended for local `.litertlm` models (RAM requirements vary by model)

## Getting Started

1. Clone the repository and open it in Android Studio.
2. Let Gradle sync, or build from the command line:
   ```bash
   ./gradlew :app:assembleDebug
   ```
3. Run unit tests:
   ```bash
   ./gradlew :app:testDebugUnitTest
   ```
4. Install on your phone or emulator and complete the setup checklist on the home screen:
   - Grant **Microphone** (and **Notifications** on Android 13+) permissions.
   - Enable **Accessibility Service** for the floating overlay.
   - Enable **Notification Listener** for OTP capture and notification replies.
5. *(Optional)* Download a `.litertlm` model from the **On-Device Model Store** or import a local file via **Import Local .litertlm File**.

## Project Structure

```text
app/src/main/java/com/pocketagent/app/
├── MainActivity.kt                  # Dashboard, readiness checks, model store, settings UI
├── agent/
│   ├── AgentModels.kt               # Data models, risk tiers, and JSON tool-call parser
│   ├── LocalCommandParser.kt        # Offline regex parser for common phone actions
│   └── RiskGatedToolExecutor.kt     # Tiered permission gate and Android action handlers
├── ai/
│   ├── AgentBrainRouter.kt          # Routes prompts between local LLM and cloud providers
│   ├── CloudRestClients.kt          # Gemini and OpenAI REST clients
│   ├── LocalLiteRtEngine.kt         # LiteRT-LM engine wrapper with GPU/CPU fallback
│   ├── ModelCatalog.kt              # Model list, device specs, compatibility scoring
│   └── ModelDownloadManager.kt      # Resumable OkHttp model downloader
├── data/
│   ├── AgentPreferences.kt          # DataStore settings and in-memory runtime log
│   └── MemoryVaultDb.kt             # Room database for local notes
├── security/
│   ├── PiiScrubber.kt               # Redacts emails, phones, cards, and SSNs before cloud calls
│   └── SecretVault.kt               # Tink AES-256-GCM key storage backed by Android Keystore
├── service/
│   ├── AgentAccessibilityService.kt # Floating bubble, overlay UI, screen actions
│   └── AgentNotificationListener.kt # In-memory OTP capture and inline reply hooks
└── voice/
    └── VoiceController.kt           # SpeechRecognizer (on-device + fallback) and TTS
```

## Privacy & Security

- No API keys are bundled in the repository or APK. Cloud keys are entered by the user at runtime and encrypted on device.
- Backups and cleartext HTTP traffic are disabled (`allowBackup="false"`, `fullBackupContent="false"`, `usesCleartextTraffic="false"`).
- Both Accessibility and Notification Listener services are non-exported and bound only by the Android system.
- Local model files (`*.litertlm`), signing keys, and `local.properties` are excluded via `.gitignore`.
- When cloud fallback is enabled, emails, phone numbers, card numbers, and SSNs can be replaced with placeholders locally before the request leaves the phone and restored in the response.

## Troubleshooting

- **Voice recognition fails on device**: Open Android Settings and install the offline speech recognition pack for your language, or turn off *Prefer offline speech recognition* in the app. The controller also falls back to the standard recognizer automatically when needed.
- **Model won't load on GPU**: Enable/leave on auto CPU fallback in the app. Larger models may run slowly or fail to load on devices with less RAM than listed in the model store.
- **Floating bubble disappeared**: Re-check that the Accessibility Service is still enabled in Android Settings, or tap **Reset Bubble** in the top bar.

## Tests

Unit tests live under `app/src/test/java/com/pocketagent/app/` and cover:
- Offline command parsing (`LocalCommandParserTest`)
- JSON tool-call extraction (`ToolCallParserTest`)
- PII redaction and restoration (`PiiScrubberTest`)
- OTP extraction (`NotificationOtpTest`)
- Model compatibility scoring and byte formatting (`ModelCatalogTest`)
