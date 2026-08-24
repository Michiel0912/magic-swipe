@echo off
setlocal
cd /d "%~dp0"
set ADB=adb
if exist C:\platform_tools\adb.exe set ADB=C:\platform_tools\adb.exe

"%ADB%" get-state 1>nul 2>nul || (
  echo No ADB device found.
  pause
  exit /b 1
)

set OUT=MagicSwipe-v0.4.2-diag1-EdgeBackDiag.txt

echo ===== MAGIC SWIPE 0.4.2-diag1 LOG COLLECTOR =====
echo Clearing old logcat data...
"%ADB%" logcat -c

echo.
echo Now reproduce the issue:
echo   1. Leave Magic Swipe Accessibility enabled.
echo   2. Open the screen that triggers Google Password Manager/autofill.
echo   3. Let the popup sit for about 10 seconds.
echo   4. If possible, close and reopen it once.
echo   5. Return here and press any key.
echo.
pause

(
  echo ===== PACKAGE =====
  "%ADB%" shell dumpsys package be.michiel.edgeback ^| findstr /R /C:"versionCode=" /C:"versionName="
  echo.
  echo ===== EDGEBACKDIAG =====
  "%ADB%" logcat -d -v threadtime EdgeBackDiag:D *:S
) > "%OUT%"

echo.
echo Saved: %CD%\%OUT%
echo Send that txt file back to ChatGPT for analysis.
pause
