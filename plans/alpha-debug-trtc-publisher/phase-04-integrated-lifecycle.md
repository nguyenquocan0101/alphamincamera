# Phase 04 — Integrated lifecycle and launcher

## Work

- Add an explicit, opt-in PowerShell launcher that checks the intended serial, verifies ADB transport
  (USB or approved ADB-over-Wi-Fi), force-stops `com.ubt.mini.videolive`, starts relay, installs/
  starts the debug APK, and prints only URLs and redacted IDs.
- After force-stop, verify the `VideoLive` process and camera ownership are gone (for example via
  `dumpsys media.camera`/process inspection with bounded retry) before opening the publisher; a
  vendor watchdog restart is a failed precondition, not a reason to race two camera clients.
- Add the dedicated camera-start command path: browser `request-start` -> relay pending command ->
  `RobotLanService` camera poll/command handler -> publisher start. It must not reuse movement
  frames. If the robot command path is unavailable, the launcher remains the documented fallback
  and the browser reports `publisher_not_running`.
- Add health/status diagnostics and a Stop-all command. Keep force-stop outside APK code because a
  normal app cannot reliably terminate the system camera owner.
- Exercise movement commands while publisher starts/stops and while TRTC reports errors.

## Acceptance

- Startup ordering is deterministic and reversible; no command targets an unverified device.
- Camera lifecycle never changes movement HTTP/WS status or deadman behavior; TRTC callbacks run on
  a separate executor.
- Page load either starts/discovers a publisher through the command path or produces a bounded,
  diagnosable unavailable state rather than waiting forever.
- The launcher/relay config supplies one explicit `robotSerial` (or the documented single-robot
  default); wrong-serial commands are rejected.
