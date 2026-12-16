# Voice Sathi AI · live demo

[Back to the README](../README.md)

## A 90-second walkthrough

Use a test phone with a Hindi voice installed. Turn on Do Not Disturb, close personal chats and hide notifications before you share the screen.

| Time | Show | What to listen for |
| --- | --- | --- |
| 0–15 s | Tap the orb. Say **“Battery kitni hai?”** | The assistant reads a device value without a cloud request. |
| 15–45 s | Use a dim test screen. Say **“Screen kala ho gaya, kuch dikh nahi raha.”** Answer **“Haan”** only after hearing the proposed brightness. | The brightness rises to 75% if system-write access is granted. |
| 45–60 s | Say **“YouTube kholo.”** | The installed app opens and the assistant speaks a confirmation. |
| 60–90 s | Use a test contact. Say **“Mamu ka WhatsApp chat khol.”** | The chat opens without sending a message. If there are multiple numbers, use a unique test contact. |

For a longer online demo, compare the grocery list in the [README](../README.md). Explain why a store with unknown delivery charges cannot win. Say **“cancel”** at the store prompt to avoid modifying a cart.

## Optional USB mirroring

The Windows helper [demo_setup.bat](../demo_setup.bat) sets manual brightness to 5 on the Android settings scale, requests a Doze exemption and starts scrcpy. These changes persist after mirroring ends. Save the original values first. Use one USB device with debugging authorized.

```powershell
adb devices
$mode = (adb -d shell settings get system screen_brightness_mode).Trim()
$level = (adb -d shell settings get system screen_brightness).Trim()
$wasListed = [bool](adb -d shell dumpsys deviceidle whitelist | Select-String ',com\.voicesathi\.ai,')
.\demo_setup.bat
```

After closing scrcpy, restore the original settings in the same PowerShell window.

```powershell
if ($level -match '^\d+$') { adb -d shell settings put system screen_brightness $level }
if ($mode -match '^[01]$') { adb -d shell settings put system screen_brightness_mode $mode }
if (!$wasListed) { adb -d shell dumpsys deviceidle whitelist -com.voicesathi.ai }
```

## Verification

Run the debug build first. The checks use Java assertions and do not initiate calls, change carrier settings or place orders. The SDK path below assumes a default Windows installation.

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\tools\check.ps1
```

- [OfflineChecks](../tools/OfflineChecks.java) covers app-open phrases and display complaints.
- [VoiceActionChecks](../tools/VoiceActionChecks.java) covers contact phrases, digits, call forwarding and Vi balance labels.
- [ShoppingChecks](../tools/ShoppingChecks.java) covers mixed Hindi lists, pack sizes, stock and fee arithmetic.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| ADB lists no phone | Use a data cable, unlock the phone and accept the USB debugging prompt. |
| Orb missing | Check microphone and overlay permissions. Reopen Voice Sathi and check its foreground notification. |
| Buttons are not detected | Confirm the accessibility service is enabled, the correct app is visible and the button is available. |
| No reply offline | Install offline Hindi speech recognition and TTS data. Try tapping the orb first. |
| Cloud action unavailable | Check connectivity, the local API key, quota and model access. Rebuild after changing local.properties. |
| Store totals incomplete | Check location, login, product availability and visible fees. Never present an unknown fee as zero. |

Use the phone's settings to disable Accessibility and revoke demo permissions when finished. Do not share private screenshots, logs, contact details or API keys.
