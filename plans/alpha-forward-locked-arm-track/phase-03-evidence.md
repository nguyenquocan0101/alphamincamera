# Phase 03 Evidence — Android Runtime and Protocol

Date: 2026-07-27  
Canonical implementation: `W:\DevPool\alphamincamera`

## Result

PASS — awaiting operator approval before Phase 04.

## Implemented contracts

- Strict `locked_forward_start`, `locked_forward_heartbeat` and
  `locked_forward_release` frames with exact integer generation/sequence and exactly motors 1–4.
- One existing relay authority owns the hold; revoked generations are permanently rejected.
- Explicit `IDLE -> PREPARING -> ACTIVE -> STOPPING -> IDLE` controller state.
- Epoch-gated pre-position, cache preparation and SDK play dispatch prevent commands after release,
  disconnect or authority loss.
- One asynchronous motors-1–4 pre-position command precedes custom-action playback.
- Deterministic managed UBX ID/cache, pinned source hash, manifest ownership, pre-journaled unique
  temp file, atomic Android rename and crash reconciliation.
- Exact custom-action SDK/provider listing before one SDK play.
- Every accepted stop attempts named custom stop and global action stop.
- Dual-stop failure or missing terminal callback after 1,000 ms latches movement unavailable until
  explicit recovery.
- Generic movement, action playback, arm movement and the HTTP debug motor endpoint are blocked
  throughout `PREPARING`, `ACTIVE` and `STOPPING`.
- No periodic arm `MotorApi` loop exists in the managed runtime.

## TDD and regression evidence

The race tests were observed RED before production changes, then GREEN after the dispatch-gate fix.
They cover:

- release before deferred pre-position, cache preparation and SDK play dispatch;
- authority revoke before a delayed old-generation start;
- stale callback/hold/generation isolation;
- competing action/manual motor ingress while locked-forward owns movement;
- exact large integer parsing;
- corrupt-cache replacement and interrupted replacement recovery.

## Verification

Command:

```powershell
.\gradlew.bat :lan-controller:testDebugUnitTest :lan-controller:lintDebug :lan-controller:assembleDebug
```

Environment-gated real fixture/export tests used:

- `ALPHA_UBX_FIXTURE=W:\DevPool\alphamincamera\tmp\alpha-forward-locked-arm-phase00\move_forward_avatar.system.ubx`
- `ALPHA_UBX_EXPORT_PATH=W:\DevPool\alphamini\tmp\phase03-final-independent-export.ubx`

Independent tester result:

- 208 tests; 0 failures; 0 errors; 0 skipped.
- `lintDebug` passed.
- `assembleDebug` passed.
- APK size: 26,814,957 bytes.
- APK SHA-256:
  `13EAF928971AD6CB90D348432EE1120B945CABF3F9D255A64FF316B569D4E3D8`.
- Export UBX size: 36,951 bytes.
- Export UBX SHA-256:
  `5AEA2446AEC2F5F9E58A8E1F65B01C2D5FF041C7C81D13ECAF9E5F26BD723BC4`.
- `git diff --check` exited 0; only pre-existing line-ending warnings were emitted for two relay
  PowerShell scripts.

Independent final review: APPROVE, no Critical or High findings.

## Deferred non-blockers

- Managed action ID lookup still reads and hashes the pinned 36,951-byte source while holding the
  controller lock; compilation itself is deferred. This bounded local read is accepted for Phase 03.
- Motor startup/power/clear-protect preparation can finish after release, but the epoch gate prevents
  the physical angle command from being dispatched.

## Hardware state

No APK was installed and no command was sent to the physical robot for this gate. The first
operator-visible test of the new browser flow is after Phase 04; full physical acceptance remains
Phase 06.
