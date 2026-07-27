# Alpha Forward with Locked Arm Track Plan

Mode: Hard  
Risk: high-risk — reverse-engineers and mutates a proprietary full-body action and drives physical hardware for up to 30 seconds.  
Spec: `spec.md`  
Test mode: default

## Goal

Replace the current competing-controller workaround with one managed custom UBX action:
`move_forward_avatar` keeps its original non-arm gait, motors 1–4 are compiled from the
selected local pose, one SDK playback lasts up to 30 seconds, and release stops it.

## Fixed decisions

1. Never modify `/system/files/actions/move_forward_avatar.ubx`.
2. Phase 00 must prove the launcher’s canonical Android/web/relay source tree before any source
   edit. The current primary candidate is the Git worktree at `W:\DevPool\alphamincamera`, launched
   by `W:\DevPool\alphamincamera\pc-relay\Alpha Camera Launcher.cmd`; every duplicate below
   `W:\DevPool\alphamini` remains a read-only reference unless the launcher chain proves otherwise.
3. Android owns UBX parsing, deterministic compilation, atomic custom-file storage, cache and
   SDK playback. The PC relay remains an opaque WebSocket transport.
4. The browser sends a snapshot containing exactly motor IDs 1–4 from the selected local pose.
5. A held W dispatches one dedicated locked-forward start correlated by `holdId`, lease generation
   and monotonic sequence. Keyboard repeat/heartbeats never start another action.
6. No `MotorApi` arm refresh runs while the custom action is active.
7. The 30-second target is `intro + N complete proved phase-matched gait cycles + outro`; no cycle
   is truncated or resampled. Exact 30,000 ms is required by the current spec and blocks if it
   cannot be constructed without changing gait timing.
8. Release and every authority-loss path stop the named custom action and call the global action
   stop fallback. Stale callbacks never restart or mutate a newer generation.
9. Before gait starts, Android pre-positions only motors 1–4 to the selected pose and waits for a
   successful SDK acknowledgement for at most 2,000 ms. Timeout/failure blocks gait playback.
10. Any failed format, checksum, phase-boundary, SDK-listing or stop gate blocks later phases.
11. The user confirmed `W:\DevPool\alphamincamera` as the intended canonical implementation repo;
    Phase 00 still verifies the launcher chain, HEAD and deployed paths before editing.
12. If exact 30,000 ms cannot be constructed from complete phase-safe cycles, implementation
    blocks; it must not truncate a gait cycle.
13. Hardware acceptance permits at most 1,500 ms physical stop latency and 100 mm residual travel.

## Runtime flow

```text
selected local pose (motors 1..4)
  -> browser locked_forward_start (holdId + generation, one per W hold)
  -> existing PC relay, opaque forwarding
  -> Android authority/generation validation
  -> pre-position motors 1..4; wait for success acknowledgement
  -> deterministic UBX compile or cache hit
  -> atomic write to /sdcard/customize/actions
  -> SDK custom-list confirmation
  -> one playCustomizeAction call (<= 30 s)

W release / blur / hidden / pagehide
  -> correlated release for the current holdId when connected
socket loss / 500 ms lease timeout / authority revoke
  -> unconditional authority stop
all stop paths -> invalidate generation before SDK calls
  -> stopCustomizeActionByName
  -> unconditional stopAction fallback
```

## Phase sequence

| Phase | Outcome | Stories |
| --- | --- | --- |
| [00 Canonical source and SDK gate](phase-00-canonical-source-sdk-gate.md) | The deployed source tree is fixed and an unchanged UBX copy is listed, played and stopped | P1 |
| [01 UBX codec](phase-01-ubx-codec.md) | A bounded parser/serializer round-trips the real file byte-identically | P1 |
| [02 Locked-arm compiler](phase-02-locked-arm-compiler.md) | Only motors 1–4 change and a phase-safe gait is compiled deterministically to 30.6 seconds | P1, P2 |
| [03 Android runtime and protocol](phase-03-android-runtime-protocol.md) | Android compiles/caches/plays one managed custom action under existing authority | P1, P2 |
| [04 Web hold control](phase-04-web-hold-control.md) | Selected pose and W lifecycle use the dedicated start/stop protocol | P1, P2 |
| [05 Integration preflight](phase-05-integration-preflight.md) | Automated suites, APK build, rollback and static contention audit pass | P1, P2 |
| [06 Hardware acceptance](phase-06-hardware-acceptance.md) | One-cycle and 30-second physical movement and stop gates pass | P1, P2 |

## Planned production surface

Phase 00 canonical source record (verified read-only on 2026-07-26):

- Git root: `W:\DevPool\alphamincamera`; HEAD
  `915765e953d52c275f510168c44b0ac1cb1e8cee`; worktree is dirty with pre-existing user changes
  and must not be cleaned or reset.
- Launcher chain: `pc-relay\Alpha Camera Launcher.cmd` →
  `pc-relay\launch-alpha-camera.ps1` → `pc-relay\start-alpha-camera-demo.ps1`.
- Android root/module/APK: `W:\DevPool\alphamincamera\alpha-code-android`,
  `:lan-controller`,
  `lan-controller\build\outputs\apk\debug\lan-controller-debug.apk`.
- Android package/component:
  `com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.MainActivity`.
- Relay: `W:\DevPool\alphamincamera\pc-relay\run-trtc-demo.ps1` starts
  `.venv\Scripts\python.exe -m uvicorn app.main:app --host 0.0.0.0 --port 8765`.
- Deployed web document root: `W:\DevPool\alphamincamera\mbot`, served by
  `pc-relay\app\main.py` at `/mbot/`.
- Android production surface: `RelayProtocol`, `RobotLanService`, command authority/coordinator,
  `RobotActionPort`/`UbtRobotActionPort`; add bounded UBX codec/compiler, managed store,
  custom-action SDK adapter and locked-forward controller.
- Web production surface: deployed `mbot\action-relay.js` and `mbot\app.js`, plus a small pure
  selected-pose/protocol helper
  if needed for deterministic tests.
- PC relay: no production change expected; add only a forwarding test if its envelope validation
  rejects the new message.
- `NO-EDIT` reference trees for this feature: `W:\DevPool\alphamini\alpha-code-android`,
  `W:\DevPool\alphamini\alphamincamera`, `W:\DevPool\alphamini\mbot`, and
  `W:\DevPool\alphamini\pc-relay`.

## Global halt gates

- The unchanged custom copy cannot be listed, played and stopped by the bundled SDK.
- Parser output differs by one byte from the input before intentional mutation.
- Motor IDs/angle encoding, length/count/timestamp semantics or gait boundary remain
  ambiguous.
- Any non-arm semantic track changes or an end/start/reset event appears inside the repeated range.
- More than one SDK play is observed during one W hold.
- A concurrent periodic arm `MotorApi` call remains active.
- Stop fails, exceeds the accepted physical bound, or a stale callback restarts movement.
- Any unexpected balance loss or physical motion occurs: use the spotter/physical stop, stop relay,
  force-stop the debug APK and end the phase.

## Rollback

Stop movement and the relay, force-stop the debug controller, remove only managed custom files
whose prefix/hash is recorded by this feature, reinstall the last accepted debug APK, restart it,
and verify camera, relay, local pose actions and unconditional stop. Never delete or alter the
system UBX or vendor applications.

## Verification commands

```powershell
Set-Location W:\DevPool\alphamincamera\alpha-code-android
.\gradlew.bat :lan-controller:testDebugUnitTest
.\gradlew.bat :lan-controller:lintDebug
.\gradlew.bat :lan-controller:assembleDebug

Set-Location W:\DevPool\alphamincamera
$webTests = Get-ChildItem -LiteralPath mbot\test -Filter *.test.cjs
node --test $webTests.FullName

Set-Location W:\DevPool\alphamincamera\pc-relay
.\.venv\Scripts\python.exe -m pytest -q
```

All production edits for this feature are restricted to the canonical Git root above.

## Session Notes
<!-- Updated by cook automatically — do not edit manually -->

**Last active:** 2026-07-27  
**Phase in progress:** phase-03-android-runtime-protocol  
**Status:** PASSED — strict protocol, single-authority runtime, epoch-gated SDK dispatch, managed
cache and fail-closed stop behavior passed the full Android gate; awaiting operator approval before
Phase 04.

### Decisions made this session

- Dedicated start/heartbeat/release frames carry one `holdId`, positive authority generation,
  monotonic sequence, selected pose ID and exactly motor IDs 1–4.
- Revoked generation high-water plus epoch-gated pre-position/cache/play dispatch closes start,
  release and reconnect check/use races.
- Generic move, action, arm and HTTP debug motor ingress are blocked in `PREPARING`, `ACTIVE` and
  `STOPPING`, so no competing MotorApi controller can run alongside the managed UBX.
- Managed cache uses pinned source SHA, deterministic ID, pre-journaled same-directory temp,
  parse/hash verification, atomic Android rename and manifest-owned cleanup.
- Every stop attempts named and global SDK layers; dual failure or a missing terminal callback after
  1,000 ms latches movement unavailable until explicit recovery.
- Independent verification: Android `208/208`, zero failures/errors/skips, lint and APK assembly
  pass. APK SHA-256:
  `13EAF928971AD6CB90D348432EE1120B945CABF3F9D255A64FF316B569D4E3D8`.
- Final tester and reviewer verdicts: `PASS` / `APPROVE`; no physical robot was touched.

### Next immediate action

Request operator approval for Phase 03 before Phase 04 browser hold-control integration.
