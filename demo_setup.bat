@echo off
setlocal EnableExtensions DisableDelayedExpansion
set "PATH=%~dp0;%PATH%;%LOCALAPPDATA%\Android\Sdk\platform-tools"
where adb.exe >nul 2>&1 || (
    echo ERROR: Install Android platform-tools or put adb.exe beside this script.
    exit /b 1
)
where scrcpy.exe >nul 2>&1 || (
    echo ERROR: Add scrcpy to PATH or put this script in the scrcpy folder.
    exit /b 1
)

echo [1/4] Checking USB connection...
adb.exe devices || goto :connectionError
set "phone="
for /f "tokens=1,2" %%A in ('adb.exe -d get-serialno 2^>nul') do if "%%B"=="" set "phone=%%A"
if not defined phone goto :connectionError
set "online="
for /f "tokens=1,2" %%A in ('adb.exe devices') do if "%%A"=="%phone%" if "%%B"=="device" set "online=yes"
if not defined online goto :connectionError
echo Using USB device %phone%

echo [2/4] Disabling auto-brightness and setting brightness to 5...
adb.exe -s "%phone%" shell settings put system screen_brightness_mode 0 || goto :settingsError
adb.exe -s "%phone%" shell settings put system screen_brightness 5 || goto :settingsError

echo [3/4] Requesting Doze exemption for Voice Sathi AI...
adb.exe -s "%phone%" shell dumpsys deviceidle whitelist +com.voicesathi.ai || goto :settingsError
adb.exe -s "%phone%" shell dumpsys deviceidle whitelist | findstr /L /C:",com.voicesathi.ai," >nul || (
    echo WARNING: Could not verify exemption. Check that com.voicesathi.ai is installed.
)

echo [4/4] Starting screen mirroring...
scrcpy.exe --serial "%phone%" --always-on-top --window-title "Voice Sathi AI - Live Demo"
exit /b %errorlevel%

:connectionError
echo ERROR: Connect exactly one USB phone, enable USB debugging, and authorize this PC.
exit /b 1

:settingsError
echo ERROR: Android rejected a setup command or the USB connection was lost.
echo Some settings may already have changed.
exit /b 1
