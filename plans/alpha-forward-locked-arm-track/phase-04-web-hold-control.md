# Phase 04 — Web Selected-Pose Hold Control

## Outcome

The deployed `mini-mbot` page starts locked-forward movement from the selected local pose and stops
on every release/loss path without duplicate starts.

## Work

1. On the initial W keydown from `IDLE`, resolve the selected local pose, snapshot motor IDs 1–4,
   create one `holdId`, enter `PREPARING` and suppress duplicate starts while preparation runs.
2. Create a unique `holdId` per initial W press and add dedicated start/heartbeat/release methods;
   keep catalog `action_start` unchanged.
3. Send one start on initial W keydown. Ignore `KeyboardEvent.repeat`; liveness frames must not
   contain start semantics.
4. While connected, send heartbeat every 100 ms and a correlated release on W keyup, blur,
   `visibilitychange` hidden, `pagehide` and control disable. On socket close/replacement, clear
   browser state; Android’s 500 ms lease timeout and relay generation revoke own the unconditional
   stop because a dead transport cannot deliver release.
5. During `PREPARING`, W remains logically held but duplicate keydown is disabled. Keyup or any
   loss path sends/carries release for that hold and returns the browser to idle; an Android
   readiness message activates movement only when its `holdId + generation` still matches.
6. Surface pre-position/compile/list timeout or failure without starting gait.
7. Show pose name, hold ID, managed action/build/cache state, active/terminal state and errors.
8. If pose is absent/incomplete, leave movement disabled and do not silently use default/original
   walking.

## Tests

- Selected pose serializes exactly motors 1–4 in stable order.
- W auto-repeat produces one start; release produces one stop request.
- A delayed release from hold A cannot stop hold B.
- Keyup during pre-position and during compile/list returns to idle; late readiness cannot activate
  the released hold.
- Blur, hidden, pagehide and relay loss each invoke the idempotent stop path.
- Half-open transport with no close frame is stopped by the 500 ms Android lease.
- Pre-position failure never transitions the UI or robot into gait-active state.
- Missing/incomplete pose fails closed.
- Existing camera, local pose editing and catalog actions retain their behavior.

## Gate

All browser tests pass against the deployed asset path identified in Phase 00; no duplicate
reference tree is edited.
