# Phase 05 — Hardware acceptance and rollback

## Preconditions

Robot is stationary in an open safe area, connected to the same Wi-Fi as the PC, has outbound
Internet/DNS access, and has official `VideoLive` closed by the launcher. All software tests and
lint/build gates pass.

## Runbook

1. Start relay and debug APK; grant Camera permission once.
2. Open `http://127.0.0.1:8765/mbot/`; wait for auto-start/auto-discovery and first frame.
3. Reload the page once and verify it reconnects to the active publisher.
4. Stop publisher; verify the camera lock is released and the page returns to waiting state.
5. Start camera again from the web and verify a new first frame without ADB.
6. End the demo with the stop script; verify the official `VideoLive` process restarts and can
   acquire the camera again.

## Pass/fail

Pass requires first-frame evidence, successful reload, bounded stop/restart, restored `VideoLive`,
and no secret in logcat/network. If camera open or first frame fails, mark the HAL/vendor limitation
and roll back; do not modify system packages or extract a signing key.
