# Phase 01 — Android video publisher

## Goal

Add a video-only foreground publisher to `lan-controller`; movement server and ActionEx behavior
must remain unchanged.

## Work

- Implement a `TrtcPublisher` boundary around the pinned LiteAV `TRTCCloud`, with a positive room
  ID supplied by relay, `alpha_robot` UserID, and UserSig fetched over a dedicated authenticated
  LAN HTTP client (`relayBaseUrl`, `relayKey`, and `robotSerial` are explicit build/runtime config).
  The client calls `POST /api/trtc/publisher/start` and never uses the movement WebSocket frames.
- Use Camera2/CameraX through the TRTC local-video path. LiteAV's `startLocalPreview` may require a
  `TXCloudVideoView`; if a headless service cannot pass a null view on this SDK/device, use a
  minimal foreground Activity/1x1 off-screen preview owned by the publisher (never the vendor
  Activity). Keep audio disabled, request runtime permission, acquire a wake lock only while
  publishing, and tear down on Stop/error/service death.
- For target SDK 34, declare `FOREGROUND_SERVICE_CAMERA`, use a `camera` foreground-service type,
  and call the camera-typed `startForeground` overload; combine with the existing `specialUse`
  declaration only if the robot OS requires it.
- Keep TRTC callbacks and camera work on a publisher executor/state machine, never on the movement
  lease/deadman executor.
- Add typed `/api/trtc/publisher/start`, `/heartbeat`, `/stop`, and `/status` calls using the
  contract in Phase 02. Enforce one local session and generation IDs; heartbeat every 5 seconds.
- Provision `relayBaseUrl`, `LAN_RELAY_KEY`, and `robotSerial` through the existing BuildConfig/
  deployment configuration, and add a dedicated OkHttp HTTP client for the command poll/ack route
  (`GET /api/trtc/publisher/command`, `POST .../ack`). Do not assume the existing movement WebSocket
  client can carry these requests.
- Redact UserSig, private key, room credentials, and raw SDK callbacks from logcat.

## Acceptance

- Start obtains a robot-scoped session and calls TRTC local video; callbacks report joined,
  publishing, and first local frame.
- Stop is idempotent and releases camera, TRTC, wake lock, and scheduler within bounded time.
- Camera errors cannot stop movement or alter its lease.

## Tests

Unit-test state transitions, duplicate starts, stale stop, permission denial, and callback-after-stop.
