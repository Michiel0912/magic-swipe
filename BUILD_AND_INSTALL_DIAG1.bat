@echo off
setlocal
cd /d "%~dp0"

echo ===== MAGIC SWIPE 0.4.2-diag1 =====
echo Diagnostic IME/password-manager build. Main/production build.ps1 is not modified.
echo.

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0signing_key_sync.ps1"
if errorlevel 1 (
  echo.
  echo SIGNING PRE-CHECK FAILED.
  pause
  exit /b 1
)

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build_diag1.ps1"
if errorlevel 1 (
  echo.
  echo DIAGNOSTIC BUILD/INSTALL FAILED.
  pause
  exit /b 1
)

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0signing_key_sync.ps1" -AfterBuild
if errorlevel 1 (
  echo.
  echo SIGNING BACKUP FAILED.
  pause
  exit /b 1
)

echo.
echo INSTALLED: MagicSwipe-v0.4.2-diag1.apk
echo Next run COLLECT_DIAG1.bat and reproduce the Google Password Manager popup.
pause
