# Phase 03 — Android Runtime and Protocol

## Outcome

Android receives one locked-forward request, compiles or reuses a managed custom UBX atomically,
confirms the SDK sees it and plays exactly once under the existing command authority.

## Work

1. Add dedicated start/heartbeat/release messages containing `holdId`, authority generation and
   monotonic sequence. Start also carries selected pose identity and exactly motor IDs 1–4. Fix the
   base action server-side; reject client paths or arbitrary action sources.
2. Add a custom-action SDK adapter and locked-forward controller behind existing generation/epoch
   ownership. Its explicit state is `IDLE -> PREPARING -> ACTIVE -> STOPPING -> IDLE`; do not create
   a second independent movement authority.
3. Before gait, issue one motors-1–4 pre-position command and wait for success. Timeout or failure
   leaves movement idle/unavailable and must not call custom play.
4. Serialize compilation per cache key. Use a unique same-directory temporary file, fsync it,
   reparse/hash it, atomically rename, and fsync the directory where supported. On startup reconcile
   stale temps against a managed manifest. Validate hash/parse on every cache hit.
5. Refresh/list the custom action deterministically and play only after its exact managed ID appears.
6. A matching release stops only its active `holdId`; stale release/heartbeat/sequence is rejected.
   Disconnect, 500 ms heartbeat timeout, authority revoke and service destruction are unconditional.
7. Release/loss in `PREPARING` invalidates `holdId + generation` immediately. Every asynchronous
   pre-position, compile, cache, list and readiness callback must recheck that identity before any
   next transition or SDK play; late success is cleanup/logging only.
8. On every accepted stop, invalidate the epoch before SDK calls, attempt named custom stop and
   always call global action stop. Aggregate both results behind the existing stop barrier.
9. If both stop calls fail or terminal success is not confirmed within 1,000 ms, latch
   `movementUnavailable`, reject every later start and clear it only through explicit controller
   restart/recovery validation.
10. Delete only files recorded by managed manifest plus prefix/hash validation.
11. Remove/bypass the 120 ms arm reapply workaround only after this path passes tests.

## Tests

- Protocol rejects missing/duplicate motors, wrong IDs, invalid angles, unknown fields/path input
  and oversized payloads.
- Pre-position success/timeout/failure; gait never starts on failure.
- Keyup/release during pre-position and during compile/list invalidates preparation; a late success
  callback never invokes custom play.
- Concurrent same-key starts, cache hit/miss, partial-write/startup cleanup, atomic rename,
  manifest ownership and corrupt-cache recovery.
- Duplicate start and keyboard heartbeat do not issue a second SDK play.
- Stop-A after start-B, reconnect generation change and stale callbacks cannot affect the newer hold.
- All authority-loss paths attempt both stop layers.
- Dual stop failure and 1,000 ms terminal timeout latch movement unavailable; later starts fail
  until explicit restart/recovery.

## Gate

Android unit tests, lint and APK assembly pass. Static/runtime tests prove zero periodic arm
`MotorApi` dispatch while a managed custom action is active.
