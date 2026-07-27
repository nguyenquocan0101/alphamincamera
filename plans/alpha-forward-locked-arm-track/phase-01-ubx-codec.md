# Phase 01 — Bounded UBX Codec

## Outcome

Parse and serialize the captured `ubx-mini` file with strict bounds and byte-identical round-trip.
No generated file is played on hardware yet.

## Work

1. Add a golden fixture derived from the real file without placing the system artifact in Git if
   licensing or repository rules prohibit it; otherwise use a deterministic redacted/minimal
   fixture plus an external hash-verified hardware fixture.
2. Create an evidence table for endianness, offsets, nested length/count fields, frame records,
   timestamps, motor mask/IDs, angle encoding, events/end markers and checksum/authentication
   fields. Each mutable field requires corroboration from vendor code/parser documentation or
   controlled vendor/card-editor UBX samples differing by one known arm value.
3. Implement a pure bounded codec. Reject unknown versions, truncation, overflow, invalid counts,
   invalid motor IDs/angles, non-monotonic timestamps and trailing data. Vendor parser evidence
   proves UBX v1 has no checksum/authentication field.
4. Preserve unknown-but-valid fields verbatim so a no-op parse/serialize emits identical bytes.

## Tests

- Exact round-trip SHA and byte equality.
- Truncated header/record, integer overflow, invalid nested length/count and trailing-data cases.
- Invalid motor, angle and timestamp cases; malformed event/end and trailing-data cases.
- Deterministic parse results across repeated runs.

## Gate

Proceed only when the real source file round-trips byte-for-byte, checksum/auth absence is proved,
and every mutable field is corroborated by vendor parser/scanner code plus the real decoded
records. Searching or replacing raw angle bytes is forbidden.
