# Phase 00 — Feasibility and SDK preflight

## Goal

Prove the project can resolve a pinned `com.tencent.liteav:LiteAVSDK_TRTC` for the robot's ABIs,
reach Tencent Cloud, and install/run the existing debug application without any privileged signing
key.

## Work

1. Record Gradle/plugin and device API/ABI; add and lock the exact LiteAV version (no `latest.release`).
2. Confirm outbound DNS/HTTPS reachability from robot and PC, plus `CAMERA`, `INTERNET`,
   `FOREGROUND_SERVICE_CAMERA`, service `foregroundServiceType="camera"`, and the matching
   `startForeground(..., FOREGROUND_SERVICE_TYPE_CAMERA)` call.
3. Build/install `com.ubtrobot.mini.sdkdemo.debug` alongside the original app. Do not change or
   re-sign `com.ubt.mini.videolive`.
4. Use the explicit PC/ADB preflight to `force-stop com.ubt.mini.videolive`, then run a minimal
   Camera2/CameraX repeating capture probe that receives a bounded number of real frames with
   timestamps. Restore the official app after the probe.
5. Run a native TRTC smoke test by calling relay `/api/trtc/publisher/start` first, then create
   `TRTCParams`, call `enterRoom`, and start the TRTC local preview/publisher path. Record
   `onEnterRoom` and the SDK's `onLocalVideoStatusUpdate`/publish-success signal; prove camera
   frames separately with the repeating-capture probe. This proves credential, native ABI, camera
   capture, and cloud access before implementing the full publisher lifecycle.
6. Test the actual service-only/headless path after the Activity is gone. If LiteAV requires a
   `TXCloudVideoView` and Android blocks a background 1x1 Activity, mark the path blocked and choose
   a kept publisher Activity or an explicitly implemented custom capturer before Phase 01.

## Acceptance

- Gradle resolves the pinned LiteAV artifact and produces a debug APK for the connected X100 device.
- Robot and PC pass the Internet/DNS preflight; a same-Wi-Fi-only setup is rejected.
- Camera permission is granted/denied deterministically and all paths close the camera.
- Probe records real repeating frames or a reproducible vendor/HAL failure. A failure is a hard
  block; no workaround may call `RTAVService` or bypass Android permissions.
- Native TRTC smoke test obtains its room/UserSig from the relay, joins successfully, and emits the
  SDK local-video publish-success status; credential rejection or missing AppID/key is an explicit
  `credential_unavailable` block.

## Tests

```powershell
.\gradlew.bat :lan-controller:testDebugUnitTest :lan-controller:lintDebug :lan-controller:assembleDebug
adb shell pm clear com.ubtrobot.mini.sdkdemo.debug
adb shell am force-stop com.ubt.mini.videolive
```
