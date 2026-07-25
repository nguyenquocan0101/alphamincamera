# Alpha Mini Camera

Camera-only demo for streaming the Alpha Mini X100 camera to a local web panel through Tencent
TRTC. The PC and robot communicate over the same Wi-Fi; USB/ADB is required only for installing
the debug APK and explicit lifecycle operations.

## Repository layout

- `alpha-code-android/lan-controller` — Android debug publisher and robot-side command listener.
- `pc-relay` — local FastAPI relay, TRTC session broker, and start/stop launchers.
- `mbot` — camera-only web viewer served at `http://127.0.0.1:8765/mbot/`.
- `plans/alpha-debug-trtc-publisher` — implementation and hardware runbook.

## Local setup

### One-click launcher

Connect and authorize the Alpha Mini over USB, then double-click:

```text
pc-relay\Alpha Camera Launcher.cmd
```

Click **Start Camera**. The launcher detects the PC's active private IPv4 address, creates the
Python environment when missing, configures the Android SDK environment, rebuilds and installs the
APK, starts the relay, and opens `http://127.0.0.1:8765/mbot/` after the Android listener is online.

The launcher uses `ALPHA_TRTC_CREDENTIAL_DUMP` when it is already configured. On the current demo
machine it otherwise uses the existing local VideoLive audit dump. Credential material is never
printed or committed.

### Manual fallback

```powershell
Set-Location .\pc-relay
py -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt -r requirements-dev.txt

# Supply authorized internal demo credentials without committing them.
$env:ALPHA_TRTC_CREDENTIAL_DUMP = 'C:\path\to\classes-dexdump.txt'

.\start-alpha-camera-demo.ps1 `
  -Serial '010058YUD18082406465' `
  -RobotSerial 'EAA019UBT10000401' `
  -RelayAddress '192.168.100.128'
```

Open `http://127.0.0.1:8765/mbot/`.

To stop the publisher, clean up the owned relay, and restore the official `VideoLive` process:

```powershell
.\stop-alpha-camera-demo.ps1 `
  -Serial '010058YUD18082406465' `
  -RobotSerial 'EAA019UBT10000401'
```

Never commit `ALPHA_TRTC_PRIVATE_KEY`, credential dumps, APK outputs, `.env`, or runtime ownership
metadata.
