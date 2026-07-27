@echo off
start "" explorer.exe "%~dp0"

set "CHROME_EXE=%ProgramFiles%\Google\Chrome\Application\chrome.exe"
if exist "%CHROME_EXE%" (
  start "" "%CHROME_EXE%" "chrome://extensions/"
  exit /b 0
)

set "CHROME_EXE=%LocalAppData%\Google\Chrome\Application\chrome.exe"
if exist "%CHROME_EXE%" start "" "%CHROME_EXE%" "chrome://extensions/"
