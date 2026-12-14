# AutoOS (Minimal AI Launcher)

A minimalist, AI-native Android Home Launcher built with **Kotlin** and **Jetpack Compose**, powered by **Google AI Studio (BYOK)**, **Google Workspace** integration, and **on-device Whisper** (`whisper.cpp`) offline speech-to-text.

## Features

- **Minimalist-First Home Screen**
  - Distraction-free OLED dark UI (`#09090B`) with an isolated live clock/date and pinned Focus Apps.
  - Long-press any app to **Pin/Unpin from Home**, open **App info**, or **Uninstall** (non-system apps).
- **All Apps Drawer**
  - Discovers all launchable installed apps via `PackageManager` (`QUERY_ALL_PACKAGES`) and stays updated on package installs/removals.
  - Alphabetical list with section headers, a **finger-scrollable A–Z index rail** with haptic feedback and a floating letter badge, instant search filtering, and a toggle for showing/hiding app icons.
- **Dual AI Brains: Claude (Anthropic BYOK) & Gemini (Google AI Studio BYOK)**
  - Choose **Claude** (`claude-sonnet-5-5`, `claude-haiku-5-5`, `claude-opus-5-5`) or **Gemini** (`gemini-3.5-flash`, `gemini-3.5-flash-lite`, `gemini-3.1-pro`) as your primary AI brain in **Settings (gear icon) → AI & Connections**, or delegate prompts between them (`ask_claude` / `ask_gemini`).
  - Function calling / tool use to launch installed apps, open system settings (`wifi`, `bluetooth`, `display`, `sound`, `battery`), run web searches, and open the phone dialer.
  - Falls back to a local zero-latency intent & math engine (`open <app>`, `24 * 7`, `wifi`, `all apps`) when no API key is set.
- **Google Account & Workspace Integration**
  - Sign in with Google (`AuthorizationClient`) to connect **Gmail** (search & send), **Google Calendar**, **Google Drive**, **Google Sheets**, **Google Docs**, **Google Tasks**, and **Google Contacts**.
- **On-Device Whisper (Offline Voice)**
  - Native `whisper.cpp` compiled via Android NDK + CMake (`arm64-v8a`) with 16 kHz mono PCM `AudioRecord` capture.
  - Download quantized GGML models (`ggml-tiny.en-q5_1.bin`, `ggml-tiny-q5_1.bin`, `ggml-base.en-q5_1.bin`) directly in Settings and use the microphone button in the Home command bar completely offline.
- **Agentic Phone-Use Hands (Accessibility Harness)**
  - `PhoneControlAccessibilityService` gives the Gemini agent real on-device eyes and hands (`get_screen_elements`, `tap_element`, `tap_xy`, `type_text`, `scroll_screen`, `press_back`, `press_home`) across up to 12 agentic tool-calling steps to open apps and complete multi-step tasks inside them.

## Project Structure

```text
app/src/main/
├── cpp/
│   ├── CMakeLists.txt
│   ├── whisper_jni.cpp
│   └── whisper.cpp/
└── java/com/minimal/ailauncher/
    ├── MainActivity.kt
    ├── ai/
    │   ├── AiCommandEngine.kt
    │   └── GeminiAiProvider.kt
    ├── data/
    │   ├── AppIconCache.kt
    │   ├── AppInfo.kt
    │   ├── InstalledAppsRepository.kt
    │   └── PreferencesRepository.kt
    ├── google/
    │   ├── GoogleAuthManager.kt
    │   └── GoogleWorkspaceClient.kt
    ├── ui/
    │   ├── LauncherViewModel.kt
    │   ├── components/AppRow.kt
    │   ├── screens/
    │   │   ├── AllAppsScreen.kt
    │   │   ├── HomeScreen.kt
    │   │   └── SettingsScreen.kt
    │   └── theme/Theme.kt
    └── voice/
        ├── AudioCapture.kt
        ├── WhisperLib.kt
        └── WhisperModelManager.kt
```

## Build & Setup

### Prerequisites
- Android Studio (with Android SDK Platform 35, Build-Tools 35.0.0, NDK `28.2.13676358`, CMake `3.22.1`)
- JDK 17+ (tested with Android Studio's JBR)

### Build & Install via Gradle
```powershell
.\gradlew.bat :app:assembleRelease :app:testDebugUnitTest
adb install -r app\build\outputs\apk\release\app-release.apk
```

### Google Workspace OAuth Setup (Optional)
To use Google Sign-In for Gmail, Calendar, Drive, and Tasks:
1. Create an Android OAuth 2.0 Client ID in [Google Cloud Console](https://console.cloud.google.com/) matching package `com.minimal.ailauncher` and your signing SHA-1 fingerprint.
2. Enable the **Gmail API**, **Google Calendar API**, **Google Drive API**, and **Google Tasks API** in your project.
3. Open **Settings → Google Account & Workspace → Sign in with Google** inside the launcher.
