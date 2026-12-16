# Voice Sathi AI — Hands-Free Hindi Voice Assistant for Accessibility

**Voice Sathi AI** is an Android accessibility-first, hands-free voice assistant built in Java for **illiterate, blind, elderly, and physically disabled users** who cannot navigate mobile apps manually.

It floats as a glowing, draggable AI orb over every app and combines an **offline sub-300ms fast-path** with **Google Gemini (`gemini-2.5-flash`)** and **on-device ML Kit Vision**, speaking back in warm, natural Indian Hindi.

---

## Core Architecture

| Component | Role |
| :--- | :--- |
| **`FloatingAssistantService`** | Foreground Service (`microphone` + `SYSTEM_ALERT_WINDOW`) rendering a draggable glowing orb with color & haptic feedback (`Blue` listening, `Amber` processing, `Green` success, `Red` scam/danger) and a continuous `hi-IN` / `en-IN` `SpeechRecognizer` loop (`"Sathi"`, `"Saathi"`, `"Bhai"` wake words or tap-to-talk). |
| **`HumanVoiceEngine`** | Configures Android `TextToSpeech` with `Locale("hi", "IN")`, selects the highest-quality neural/network Hindi voice, sets warm pitch (`1.05f`) and rate (`0.95f`), and drives a seamless echo-free mic loop via `onSpeechDone`. |
| **`HybridIntentRouter`** | Routes offline commands (`<300ms`) locally and sends complex multi-app, screen-reading, or reasoning tasks to `gemini-2.5-flash` with live device state and screen UI context. |
| **`VoiceAccessibilityService`** | Universal UI navigator (`dumpScreenJson()`, `clickByText()`, `tapAt()`, `scrollForward()`, `takeScreenshot()`, `goBack()`, `goHome()`, `openQuickSettings()`) with a strict safety blocklist rejecting `"Delete"`, `"Factory Reset"`, `"Format"`, and `"Uninstall"`. |
| **`ActionExecutor`** | Executes Mom Essentials (contact save, WhatsApp messaging with mandatory confirmation, screenshot share), GPay UPI guide, Blinkit vs Zepto shopping flow, AI Phone Doctor self-healing, and Camera World Reader (`CameraReaderActivity`). |
| **`SmartGalleryShareManager`** | Multi-slot date & visual/OCR gallery search using `MediaStore` + ML Kit (`image-labeling` & `text-recognition`), accessible Row/Column floating grid overlay, dual voice + touch selection, sensitive ID privacy warnings, and WhatsApp send. |
| **`MainActivity`** | Single-screen setup wizard requesting runtime permissions, `SYSTEM_ALERT_WINDOW`, `WRITE_SETTINGS`, and `VoiceAccessibilityService`, then starting `FloatingAssistantService` and minimizing itself. |

---

## Key Features

- **Offline Local Fast-Path (`<300ms`, no internet):** Torch/Flashlight toggle, Volume up/down, Battery status, Time/Date, Direct contact call, and **Emergency SOS** (`"Bachao"` / `"Madad karo"` -> loud alarm + GPS location via SMS & WhatsApp).
- **Safe App & Messaging Controls:** Strict `OPEN_APP` vs `WHATSAPP_MSG` separation (`"WhatsApp kholo"` opens WhatsApp; sending messages requires exact/whole-word contact match + explicit Hindi voice confirmation).
- **Safe GPay UPI Guide:** Double voice confirmation and guided UPI flow that stops safely at the UPI PIN screen.
- **Blinkit vs Zepto Live Price Comparison:** Compares live grocery prices across Blinkit and Zepto screens in simple spoken Hindi.
- **AI Phone Doctor:** Reads `Settings.System`, `AudioManager`, `StatFs` storage, and screen state (`DeviceStateCollector`) to diagnose issues in plain Hindi and self-heal (max 6 steps) after `"Haan"`.
- **"Meri Aankhein" Camera World Reader:** Captures a rear-camera frame via `CameraReaderActivity` and uses `gemini-2.5-flash` multimodal vision to read medicine strips, currency notes, and bills aloud in Hindi.
- **Smart Gallery Vision & Hybrid WhatsApp Share:** Finds photos by date + scene/OCR (`"23 November 2026 ki Diwali pic bhejo Hasan ko WhatsApp par"`), overlays Row/Column badges, and supports both voice (`"Row 2 ki 1st pic"`) and manual touch selection.

---

## Setup & Build

1. **Clone the repository:**
   ```bash
   git clone https://github.com/hasansaiyyed1990-cloud/voice-sathi-final-hackathon.git
   cd voice-sathi-final-hackathon
   ```

2. **Configure `local.properties`** (not committed to Git):
   ```properties
   sdk.dir=C\:\\Users\\<USER>\\AppData\\Local\\Android\\Sdk
   GEMINI_API_KEY=your_gemini_api_key_here
   ```

3. **Build & Install Debug APK:**
   ```powershell
   .\gradlew.bat assembleDebug --no-daemon --max-workers=1
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```

4. **First-Time Phone Setup:**
   - Open **Voice Sathi AI**, tap **Grant Permissions & Start Sathi**, and allow **Display over other apps** + **Modify system settings**.
   - Enable **Voice Sathi Screen Assistant** in **Accessibility Settings**.
   - Tap the glowing orb or say **"Sathi"** from any screen.
