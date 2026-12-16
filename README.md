# Voice Sathi AI

Voice Sathi AI is an Android voice assistant for Indian families. It helps illiterate, blind, and elderly users control their phone with simple Hindi voice commands. It works offline for common tasks and uses Google Gemini for harder tasks.

## Features

- Hindi voice commands with wake word "Sathi" / "Bhai".
- Offline app launcher for WhatsApp, Google Pay, Blinkit, Zepto, YouTube, Chrome, and other installed apps.
- GPay UPI payments by voice, with two Hindi voice confirmations before opening Google Pay.
- Automatic Google Pay screen navigation using the Accessibility Service, stopping at the UPI PIN screen.
- WhatsApp message sending by voice.
- Phone health diagnosis and simple fixes.
- Camera world reader ("Meri Aankhein") using on-device ML Kit and Gemini.
- Grocery price comparison for Blinkit and Zepto.
- Emergency SOS with alarm, GPS location, SMS, and WhatsApp.

## Tech stack

- Language: Java
- Platform: Android (minSdk 26, targetSdk 34, compileSdk 35)
- Build: Gradle 8.11.1, Android Gradle Plugin 8.7.2
- AI: Google Gemini 2.5 Flash
- ML: Google ML Kit (image labeling, text recognition)
- UI: AndroidX AppCompat, Material Components

## Prerequisites

- Android Studio (or Android SDK command-line tools)
- JDK 17
- Android SDK with platform `android-35`
- An Android device or emulator with Android 8.0 (API 26) or newer
- ADB for install and testing

## Setup

1. Clone the repository.
2. Create a file named `local.properties` in the project root.
3. Add the Android SDK path and your Gemini API key:

```properties
sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
GEMINI_API_KEY=YOUR_AIzaSy_KEY
```

4. (Optional) A verified key can be stored as `GEMINI_VERIFIED_KEY`.

## Build

```bash
./gradlew.bat assembleDebug --no-daemon --max-workers=1
```

On Windows use `gradlew.bat`. On macOS/Linux use `./gradlew`.

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## First run on a device

1. Open the app.
2. Grant all requested permissions (mic, contacts, call, camera, location, SMS, notifications).
3. Allow "Display over other apps" and "Modify system settings".
4. Enable the "Voice Sathi Screen Assistant" Accessibility Service in Android settings.
5. The app starts a foreground service and shows a floating orb. Tap the orb and speak.

## Voice commands

- Open an app: "WhatsApp kholo", "GPay kholo", "Blinkit kholo", "Zepto kholo".
- Pay with GPay: "gpay se <name> ko <amount> bhej", for example "gpay se Rahul ko 500 bhej".
  - The assistant asks two Hindi confirmations before opening Google Pay.
  - It stops at the UPI PIN screen and says: "Amount bhar diya hai, ab suraksha ke liye apna UPI PIN khud daalein."
- WhatsApp message: "WhatsApp par <name> ko <message> bhej".
- Phone health: "phone theek karo" or describe the issue.
- Camera reader: "meri aankhein" then point the camera at an object.
- Emergency: "bachao" or "madad karo".

## GPay automation notes

- Google Pay must be installed (`com.google.android.apps.nbu.paisa.user`).
- The flow uses the Accessibility Service to tap and type on Google Pay screens.
- It never enters the UPI PIN. The user enters the PIN manually.
- On devices where Google Pay is locked behind a Google PIN, the accessibility steps cannot run until Google Pay is unlocked.

## Project structure

```
app/src/main/java/com/voicesathi/ai/
  MainActivity.java              Permission and setup screen
  FloatingAssistantService.java  Foreground service, orb, speech loop
  HybridIntentRouter.java        Offline fast path + Gemini routing
  ActionExecutor.java            Contacts, WhatsApp, GPay flow, camera, phone doctor
  OfflineApps.java               Offline app launcher
  VoiceAccessibilityService.java  Accessibility helpers
  ...
app/src/main/AndroidManifest.xml
app/src/main/res/
```

## Permissions

The app requests microphone, contacts, call, camera, location, SMS, storage/media, overlay, write settings, foreground service (microphone type), and notification permissions. The accessibility service must be enabled by the user.

## Security

- Do not commit `local.properties`. It contains your SDK path and API key.
- The Gemini API key is read from `local.properties` into `BuildConfig.GEMINI_API_KEY`.
- The app never stores or transmits the UPI PIN.

## License

MIT License. See LICENSE file if present.
