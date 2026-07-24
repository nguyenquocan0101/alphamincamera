# Phase 03 — mBot auto-discovery receive-only viewer

## Goal

Opening `/mbot/` requests camera start, discovers the active publisher, and displays live video
without manual room entry. For this demo the UI is camera-only: old mBot movement/LED panels are
hidden or removed, global WASD/keyboard handlers are disabled, and camera actions emit zero
movement/LED requests while their backend remains untouched.

## Work

- Call relay `request-start` once, then poll `GET /api/trtc/publisher/session` with bounded backoff;
  when a generation changes, leave the old room and obtain a fresh viewer UserSig.
- Join using one pinned `trtc-sdk-v5` version (no `@latest`); enumerate existing remote users after
  `enterRoom` as well as handling `REMOTE_USER_ENTER`, then call `startRemoteVideo` into the video
  container.
- Clear the SDK-created child `<video>` and stop remote tracks on Stop before reconnecting.
- Add a camera arbiter/UI guard: disable snapshot or other raw-camera calls while TRTC is live and
  return `camera_busy` without tearing down the publisher.
- Render explicit states: waiting for publisher, connecting, first frame, stopped, expired, and
  error, including `publisher_not_running`. Do not auto-start movement or reconnect indefinitely.

## Acceptance

- Browser integration tests verify request-start, empty-session, generation replacement, existing-
  publisher enumeration, first-frame, stop, credential-error, camera-busy, and zero-movement-
  request paths.
- Hardware evidence includes a non-empty video element and first-frame event, not merely
  `enterRoom` success.
