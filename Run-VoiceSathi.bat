@echo off
setlocal
set "adb=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not exist "%adb%" set "adb=C:\Users\MSI\AppData\Local\Android\Sdk\platform-tools\adb.exe"
if not exist "%adb%" set "adb=adb.exe"
set "apk=%~dp0app\build\outputs\apk\debug\app-debug.apk"
if not exist "%apk%" (
    echo APK missing. Run gradlew assembleDebug in the project folder.
    goto failed
)
"%adb%" devices
"%adb%" -d get-state >nul 2>&1 || (
    echo Connect one Android phone via USB, enable USB debugging and tap Allow.
    goto failed
)
"%adb%" -d install -r "%apk%" || goto failed
"%adb%" -d shell am start -W -n com.voicesathi.ai/.MainActivity || goto failed
exit /b 0
:failed
pause
exit /b 1
