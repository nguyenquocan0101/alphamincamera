# Alpha Debug TRTC Publisher — Implementation Plan

Mode: Hard
Risk: high-risk — this combines Android camera HAL access, a third-party realtime media SDK,
short-lived credentials, LAN session orchestration, and supervised robot hardware.
Test mode: default (unit/integration/static checks first; hardware only after all software gates).

## Scope challenge

- **Exists?** Partial. `alpha-code-android/lan-controller` already owns the debug LAN movement
  service and has CAMERA/foreground-service permissions, but it has no TRTC publisher. `pc-relay`
  can mint credentials, while `mbot` currently requires a manually entered room ID.
- **Minimum?** A video-only debug APK that captures Alpha's camera and publishes one TRTC stream;
  a relay session API that exposes the active room; and a camera-only mBot page that automatically
  discovers and displays that stream. Old mBot movement/LED controls are hidden for this demo;
  movement, BLE, audio, and recording backends remain untouched.
- **Complexity:** Hard. The first phase is a feasibility gate; a clean browser `enterRoom` is not
  sufficient—acceptance requires a real first video frame.

## Supersedes

This plan supersedes the official-`RTAVService`/WebRTC-camera approaches in
`plans/robot-trtc-live-camera` and `plans/mbot-alpha-camera-panel` for this direction. Do not patch,
replace, or re-sign `VideoLive`, and do not invoke signature-protected `RTAVService` from the debug
APK. The official app may be force-stopped by an explicit PC/ADB test step to release the camera.

## Hard prerequisites and trigger decision

- TRTC media uses Tencent Cloud: robot, PC relay, and browser need outbound Internet/DNS access;
  shared Wi-Fi alone is insufficient.
- The embedded legacy EC key is an internal-demo dependency only. Without owner access to the
  Tencent Console there is no rotation/revocation path; a rejected AppID/key blocks this route.
- Web auto-open is backed by a dedicated camera-start command to the running `RobotLanService`
  (separate from movement frames). The PC/ADB launcher is the fallback when the service is not
  reachable. If no publisher can be started, the page reports `publisher_not_running`.
- Session state and authentication are scoped by `robotSerial`; the manager is not global.

## Target flow

```text
PC launch script -- force-stop com.ubt.mini.videolive (optional, explicit)
        |
        v
Alpha debug APK (com.ubtrobot.mini.sdkdemo.debug)
  Camera2/CameraX -> Tencent LiteAVSDK_TRTC -> POST /api/trtc/publisher/start
        |                                  |
        |                                  +--> PC relay creates session + roomId
        |                                       (private key stays in relay process)
        +--> PUT heartbeat / POST stop; no SDKSecretKey in APK

mbot /mbot/ -- request camera start, then poll GET /api/trtc/publisher/session
        -> GET viewer credential -> TRTC Web SDK receive-only
        -> enumerate existing remote users -> first video frame
```

The relay carries metadata only; TRTC media is not proxied through the PC. There is one active
publisher per robot, with generation/TTL cleanup. Movement WebSocket, deadman, and BLE state are
untouched by camera errors.

## Security and credential rules

- `SDKAppID` is configuration (`1400204751` for the internal demo).
- `UserID` is an opaque configured identity (`alpha_robot` for the APK, `web_viewer_pc` for mBot).
- `UserSig` is minted by `pc-relay`; the EC private key/SDKSecretKey is process memory only,
  supplied via environment or the existing internal extraction script. It is never committed,
  logged, sent to the APK, or bundled in JavaScript.
- Browser and APK receive only short-lived UserSigs and room/session metadata. No credentials are
  persisted in localStorage, files, or Android preferences.
- This embedded key is for an authorized internal demo only; production requires an owner-managed
  Tencent Cloud AppID/secret and key rotation.

## Phase sequence and gates

| Phase | Deliverable | Gate |
| --- | --- | --- |
| [x] [00 Feasibility and SDK preflight](phase-00-feasibility-sdk.md) | Confirm LiteAV dependency/ABI, camera permission, and a signed debug build without touching VideoLive | Passed on connected X100 |
| [x] [01 Android publisher](phase-01-android-publisher.md) | Video-only foreground publisher, Camera2/CameraX lifecycle, start/heartbeat/stop client | ADB log proves publish success and deterministic stop |
| [x] [02 Relay session broker](phase-02-relay-session-broker.md) | Single-publisher session manager, room allocation, viewer/publisher credentials, TTL cleanup | Relay tests cover stale/generation/duplicate starts |
| [x] [03 mBot auto-discovery viewer](phase-03-mbot-auto-viewer.md) | Poll active session, join receive-only TRTC room, render first frame, reconnect/stop UI | Browser tests prove first-frame/empty-session/error states |
| [x] [04 Integrated lifecycle and launcher](phase-04-integrated-lifecycle.md) | Explicit force-stop launcher, APK/relay startup ordering, health/status diagnostics | No secret leakage; movement remains available during camera failure |
| [05 Hardware acceptance and rollback](phase-05-hardware-acceptance.md) | Supervised robot runbook and evidence | Real first frame + clean stop; otherwise declare HAL block |

Do not proceed after a failed gate. If native TRTC join/publish or a repeating camera capture fails
while `VideoLive` is stopped, stop this route and report the HAL/vendor limitation; do not disable
safety checks or modify system APKs.

## Required verification commands

```powershell
# Android unit/lint/build
Set-Location W:\DevPool\alphamincamera\alpha-code-android
.\gradlew.bat :lan-controller:testDebugUnitTest :lan-controller:lintDebug :lan-controller:assembleDebug

# Relay
Set-Location W:\DevPool\alphamincamera\pc-relay
.\.venv\Scripts\python.exe -m pytest -q

# mBot static/browser tests
Set-Location W:\DevPool\alphamincamera\mbot
node --check app.js
node --test test\*.test.mjs
```

## Rollback

Stop the publisher, call relay stop, force-stop/uninstall only the new debug APK, and restart the
archived movement APK if needed. Leave `VideoLive` and firmware unchanged. Revert the relay/mbot
feature commit if the session API contaminates movement routes. A camera failure must never issue
movement commands or change the movement lease.

## Red-team review

Addressed: Internet preflight, native TRTC smoke gate with relay bootstrap and real SDK status,
camera foreground-service declarations, robot-scoped/authenticated sessions, explicit publisher-
start trigger/ack, concrete Android HTTP configuration, already-live remote enumeration, camera
arbiter, and camera-only zero-movement UI. Remaining hard blockers are camera HAL access and
legitimate AppID/key availability.

## Cook handoff

Implement sequentially with hardware gates:

```text
$ck-cook --hard plans/alpha-debug-trtc-publisher/plan.md
```

## Session Notes
<!-- Updated by cook automatically — do not edit manually -->

**Last active:** 2026-07-25 01:46
**Phase in progress:** phase-04-integrated-lifecycle
**Status:** Complete. The installed debug APK now starts its publisher through the relay command path.

### Decisions made this session
- Pinned `LiteAVSDK_TRTC` to `13.4.0.20472`, verified present in Maven Central.
- Package both SDK-supported ABIs because the X100 reports `arm64-v8a,armeabi-v7a,armeabi`.
- Preserve the existing `specialUse` foreground-service role while declaring camera use.
- Keep both verified publisher options available for Phase 01: Activity preview and service-only null preview.
- Require relay authentication for publisher credentials and restrict debug probes to ADB/shell callers.
- Use one-shot lifecycle guards plus synchronized resource handoff for deterministic failure teardown.
- Restrict the viewer credential endpoint to `web_viewer_pc`; publisher credentials require the relay key.
- Keep Phase 01 publisher lifecycle in a dedicated camera foreground service so movement/deadman
  execution remains isolated.
- Add robot-scoped relay publisher session lifecycle with numeric expiry handling, generation-checked
  heartbeat/stop, and best-effort cleanup for a late relay start response.
- Add a loopback-only browser request path and authenticated Android command poll/ack path with
  at-least-once delivery, 15-second expiry, monotonic generation, and idempotent acknowledgement.
- Bind viewer credentials to the expected robot's currently active room and reject requests while
  no publisher is running.
- Retain retired-session tombstones so repeat stop remains idempotent within one generation while
  stale stops are rejected after restart.
- Rotate the outer video render container instead of the SDK-created child video so TRTC inline
  transforms cannot mask the camera-orientation control; this remains presentation-only.
- Keep ADB transport serial (`0100...`) separate from the vendor robot SID (`EAA...`) throughout
  launcher/relay lifecycle operations.
- Validate the connected X100 by model, device, manufacturer, and exact ADB serial before install.
- Keep the owned relay and Android publisher running after successful startup so the operator can
  inspect the live panel; the paired stop script restores VideoLive deterministically.

### Next immediate action
Finish Phase 05 by running the paired stop script and confirming that the official `VideoLive`
process restarts and can reacquire the camera.
