@echo off
setlocal

where pwsh.exe >nul 2>&1
if %errorlevel% equ 0 (
    start "" pwsh.exe -NoProfile -ExecutionPolicy Bypass -STA -File "%~dp0launch-alpha-camera.ps1"
) else (
    start "" powershell.exe -NoProfile -ExecutionPolicy Bypass -STA -File "%~dp0launch-alpha-camera.ps1"
)

endlocal
