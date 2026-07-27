# Phase 05 — Integration and Deployment Preflight

## Outcome

The complete build is test-clean, configured for the current relay, free of competing arm writes
and ready for supervised hardware acceptance with a tested rollback.

## Work

1. Run Android, browser and relay suites from canonical paths.
2. Add an end-to-end fake-SDK test from WebSocket start through compile/cache/play and release stop.
3. Audit one W hold for exactly one custom play, zero periodic arm moves and both stop attempts.
4. Build the debug APK using the existing launcher/configuration path.
5. Reconfirm the Phase 00 package/signature/APK/source hashes and managed inventory.
6. Rehearse rollback: remove only managed cache files and restore the previous app without touching
   vendor/system data.

## Gate

- Unit/integration tests, lint and assembly pass.
- No secret, source UBX binary, build output or credential dump is added to Git.
- No unresolved path placeholder remains in `plan.md`.
- Independent review approves before installing the hardware-test APK.
