# Phase 02 — Locked-Arm Compiler Evidence

## Deterministic composition

- Source SHA-256:
  `82420750B70B2D46D421CF872E885B2CF9C034DA427AF23B452A16D7FC7E5B5E`
- Selected groups in both arm and leg layers: intro `0`, cycles `1..13`, outro `21`.
- All 20 source cycle frame streams are byte-identical within their respective layer.
- Source cycle 13 and cycle 20 end with the same leg pose and delta.
- Outro timestamps are rebased from `450..460` to `296..306`.
- Output duration: `306 ticks × 100 ms = 30,600 ms`.
- Output size: `24,687` bytes.
- Output SHA-256 for pose `149/120/90/120`:
  `F2B769A4DF89C1A3ECB00878E11576024A56507ED73892E4CEB94BA4FF7C4017`.
- Output contains `320` arm samples and `492` leg samples.

The compiler removes the same seven complete cycle groups from both motor layers, updates only
the enclosing length/count/time fields and rebased outro timestamps, and then sets every retained
layer-7 angle word from the canonical four-motor pose. It reparses and verifies its output.

## Automated gates

- Android: `171/171` tests passed, zero failures/errors/skips.
- Real compiler golden fixture ran without skip.
- Lint: zero errors.
- APK assembly: passed.
- Relay: `86/86` tests passed.
- Independent review: approved before hardware smoke.

## Original-length hardware smoke

Evidence:
`pc-relay/artifacts/alpha-action-phase02-smoke-20260726.json`

- Neutral locked-arm candidate SHA-256:
  `5AEA2446AEC2F5F9E58A8E1F65B01C2D5FF041C7C81D13ECAF9E5F26BD723BC4`.
- Independent byte diff allowed changes only within decoded layer-7 angle words.
- Candidate push/pull SHA matched.
- Vendor scan listed exactly the managed custom action.
- Playback was accepted and stopped after `800 ms`.
- Named stop and unconditional global stop were both attempted.
- Terminal callback state: `STOPPED`.
- System action SHA before/after remained identical.
- Custom file and provider inventories returned to their empty baselines.
- Cleanup errors: none.

The 30.6-second compiled artifact was not played in Phase 02; full-duration physical acceptance
remains in Phase 06.
