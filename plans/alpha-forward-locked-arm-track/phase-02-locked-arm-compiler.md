# Phase 02 — Deterministic Locked-Arm Compiler

## Outcome

Compile the base action with fixed arm motors 1–4 and the operator-approved phase-safe gait
duration `30,600 ms` while preserving every non-arm track.

## Work

1. Canonicalize input as ordered `(1,2,3,4)` motor angles and validate SDK-supported ranges.
2. First implement a no-op patch using each original arm value; require byte-identical output.
3. Patch only arm fields in motion frames. Compare decoded motor 5–14 tracks, non-motion sections,
   events and metadata against the source.
4. Compile a single original-length arm-only mutation first. With a spotter, list/play/stop it and
   verify arms, legs and cleanup before any duration extension.
5. Identify a complete gait range whose non-arm start/end position, velocity/delta, event state,
   phase and timing match. Repeat only that range; retain one header/start and one terminal section.
6. Build `intro + 13 complete cycles + outro`, recomputing timestamps, counts and lengths.
   Never truncate/resample a cycle. Exact `30,600 ms` is required; UBX v1 has no checksum field.
7. Produce stable name/cache key from source SHA-256, codec version and canonical angles.

## Tests

- Same source/angles produce identical bytes and name.
- No-op patch is byte-identical.
- Exactly motors 1–4 change semantically; motors 5–14 and unrelated records do not.
- Join-boundary position, velocity/delta, event state and phase equality; timestamps increase.
- Duration is exactly 30,600 ms using complete cycles; no repeated start/end/reset event.
- Compiler fails closed when no exact safe cycle can be established.

## Gate

The original-length arm-only mutation smoke and independent byte/semantic diff must pass. The
30,600 ms composition must be proved as `intro + 13 cycles + outro`; do not concatenate whole UBX
files or require the unavailable official card editor.
