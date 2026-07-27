# Phase 06 — Supervised Hardware Acceptance

## Preconditions

Robot is on a clear floor with a spotter and immediate physical/ADB stop available. Camera and relay
are already stable. Record the system UBX SHA-256 before any movement.

## Gates

1. **Managed file:** compile one selected pose, verify deterministic ID/hash, SDK listing and one
   `playCustomizeAction`.
2. **Pre-position and short gait:** from a visibly different arm pose, request locked forward;
   verify motors 1–4 reach targets and acknowledge before custom playback begins. Run one
   original-length cycle, confirm legs move normally, release early and verify no restart.
3. **Progressive hold:** stop at 2 seconds, 10 seconds and 25 seconds in separate fresh runs.
4. **Full hold:** run one 30-second action with no second SDK play and no stationary join gap caused
   by action restart.
5. **Loss paths:** while moving, test browser blur/hidden, socket loss and authority revoke one at a
   time; each must stop and reject late callbacks.
6. **Regression:** run a saved local pose, a normal catalog action and camera live view.
7. **Integrity:** re-hash the system UBX; it must match the pre-test value exactly.

## Measurements

- Cached compile lookup dispatch: no more than 300 ms after initial W press; gait start may wait up
  to 2,000 ms for successful arm pre-position acknowledgement.
- Stop request dispatch: no more than 100 ms after W release.
- Android stop acknowledgement: no more than 1,000 ms. Physical motion ceases within 1,500 ms and
  residual forward travel is no more than 100 mm after release.
- Motor 1–4 remain within ±5° of selected targets; no repeated
  `MotorApi` correction command is permitted.
- Verify the implemented stop barrier: missing terminal success at 1,000 ms or dual stop failure
  latches `movementUnavailable`; a later start is rejected until explicit controller
  restart/recovery validation.

## Acceptance

Operator and spotter must accept each gate before the next. A failure rolls back immediately and
returns the plan to the responsible phase; it is never waived for the demo.
