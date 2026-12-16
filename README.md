# Voice Sathi AI

**A Hindi and Hinglish voice assistant for Android that helps people use the phone they already have.**

[Try the demo](docs/DEMO.md) · [Build the app](#build-and-install) · [Explore the code](#how-it-works) · [Privacy and limits](#privacy-and-limits)

> **You** — “Sathi, screen kala ho gaya. Kuch dikh nahi raha.”
>
> **Voice Sathi** — “अभी स्क्रीन की रोशनी 2 प्रतिशत है। क्या मैं स्क्रीन की रोशनी 75 प्रतिशत कर दूँ?”
>
> **You** — “Haan.”
>
> **Voice Sathi** — “स्क्रीन की रोशनी 75 प्रतिशत कर दी।”

This is the Phone Doctor demo. The assistant reads the brightness setting, asks permission, and applies the change locally. Someone who cannot see the screen can recover without finding a slider or opening a menu.

## Why we built it

A familiar task like opening a family chat can require reading labels, typing a name, and finding a small button. Voice Sathi puts a draggable microphone orb over the current app. People with low vision, limited mobility, or limited reading confidence can ask for help in Hindi and hear what happened.

## What to try

| Say this | What happens | What it needs |
| --- | --- | --- |
| “Sathi, YouTube kholo” | Opens a matching installed app using Android's package manager. | A launchable app |
| “Battery kitni hai?” | Speaks a device status update. | Local device state |
| “Mamu ka WhatsApp chat khol” | Looks up the contact and opens the chat. | Contacts and WhatsApp |
| “Ad skip kar” | Looks for a visible Skip button in YouTube. | Accessibility and a skippable ad |
| “Mera data kitna bacha hai?” | Opens Vi and looks for a remaining-data label in GB or MB. | A signed-in Vi account and a readable dashboard |
| “Dawai padh do” | Opens the camera reader for an image description. | Camera, internet and Gemini |
| “Aadha liter Amul doodh, 1 kg tamatar, 1 kg aloo, 1 kg soyabean mangwana hai” | Parses four products, compares available prices and asks which store to use. | Internet, supported stores and visible prices |

### Shopping and payments

- **Grocery** compares Blinkit, Zepto and Instamart. **Other shopping** compares Amazon and Flipkart. The comparison uses item prices, delivery, handling and any known free-delivery threshold. Incomplete prices and out-of-stock carts are excluded from ranking.
- A store choice can add items to a real cart. The assistant checks the visible total and asks about COD or GPay. The user completes checkout. Cancelling may leave items in the cart.
- “Mamu ko 10 rs bhejo NKGSB bank se” demonstrates contact readback and payment confirmation. Unlock the app and enter any PIN privately inside GPay. Never speak a PIN or OTP. Use a test contact and cancel before handoff during demos.
- WhatsApp video calls and SIM forwarding are real actions. A confirmed forwarding request can redirect incoming calls. Support depends on the phone and carrier.

## Build and install

| Android | Toolchain |
| --- | --- |
| Android 8.0+ (API 26), target 34, compile 35 | Java 17, Android Gradle Plugin 8.7.2, Gradle wrapper 8.11.1 |

Install a JDK 17, Android SDK Platform 35, build tools and platform tools. Put `adb` on PATH. The Gradle wrapper is included. Android Studio is optional.

```powershell
git clone https://github.com/hasansaiyyed1990-cloud/voice-sathi-final-hackathon.git
cd voice-sathi-final-hackathon
```

Create `local.properties` at the repository root. Adjust the SDK path for your machine. Leave the key empty for local-only testing.

```properties
sdk.dir=C:/Users/YOUR_USER/AppData/Local/Android/Sdk
GEMINI_API_KEY=
```

For cloud features, use your own [Gemini API key](https://aistudio.google.com/apikey). Keep this file local. The first build needs internet to download dependencies.

```powershell
.\gradlew.bat assembleDebug --no-daemon --max-workers=1
adb devices
adb -d install -r app/build/outputs/apk/debug/app-debug.apk
adb -d shell am start -n com.voicesathi.ai/.MainActivity
```

On macOS or Linux, use `./gradlew assembleDebug`. The output is `app/build/outputs/apk/debug/app-debug.apk`.

### Set up the phone

1. Open **Voice Sathi AI** and tap **Grant Permissions & Start Sathi**. Review the requested permissions on a test phone.
2. Allow **Display over other apps** for the orb. **Modify system settings** allows Phone Doctor to adjust brightness.
3. In Android Accessibility settings, enable **Voice Sathi Screen Assistant** if you want screen reading and interaction. Return to Voice Sathi.
4. Tap the orb and say “YouTube kholo”. For hands-free use, try “Sathi, YouTube kholo”.

Local routing works without Gemini. Speech recognition and spoken replies still depend on the phone's installed language packs and recognition provider. Install Hindi speech and TTS data before an offline demo.

## How it works

```mermaid
flowchart TD
    A[Wake word or orb tap] --> B[Android SpeechRecognizer]
    B --> C[HybridIntentRouter]
    C --> D[Local commands and Phone Doctor]
    C --> E[Shopping and payment confirmations]
    C --> F[Gemini for complex requests]
    D --> G[Android intents and settings]
    E --> H[Visible app controls]
    F --> I[ActionExecutor]
    I --> G
    I --> H
    G --> J[Hindi spoken feedback]
    H --> J
```

| Source | Responsibility |
| --- | --- |
| [FloatingAssistantService](app/src/main/java/com/voicesathi/ai/FloatingAssistantService.java) · [HumanVoiceEngine](app/src/main/java/com/voicesathi/ai/HumanVoiceEngine.java) | Orb, listening turns and speech playback |
| [HybridIntentRouter](app/src/main/java/com/voicesathi/ai/HybridIntentRouter.java) · [OfflineApps](app/src/main/java/com/voicesathi/ai/OfflineApps.java) | Local intent matching, app lookup and Gemini fallback |
| [ActionExecutor](app/src/main/java/com/voicesathi/ai/ActionExecutor.java) · [VoiceAccessibilityService](app/src/main/java/com/voicesathi/ai/VoiceAccessibilityService.java) | Contacts, device actions and visible UI controls |
| [CameraReaderActivity](app/src/main/java/com/voicesathi/ai/CameraReaderActivity.java) · [SmartGalleryShareManager](app/src/main/java/com/voicesathi/ai/SmartGalleryShareManager.java) | Camera capture and ML Kit gallery search |
| [ShoppingFlow](app/src/main/java/com/voicesathi/ai/ShoppingFlow.java) · [PaymentGuide](app/src/main/java/com/voicesathi/ai/PaymentGuide.java) | Multi-step flows, confirmations and handoff |

## Privacy and limits

This is a hackathon prototype. Use a dedicated test device and sample data.

- Accessibility can read screen content and interact with other apps. Microphone, contacts, media, calls, SMS, location and camera permissions support different actions. Review them before use.
- Cloud requests can include speech transcripts, device state, screen text, shopping queries or a captured image. Avoid sensitive screens. A debug APK can expose a key compiled into it. Never distribute a key-bearing APK. Use a server-side credential service before public deployment.
- Third-party app layouts, localization, account state and network conditions affect results. If a number, price or button is unclear, check it manually. Camera descriptions are unsuitable for deciding medication or dosage.

See the [demo and testing guide](docs/DEMO.md) for a rehearsal plan, troubleshooting and cleanup.
