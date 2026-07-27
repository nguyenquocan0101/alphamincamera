# Phase 01 — UBX Evidence

## Golden source

- File: `move_forward_avatar.system.ubx`
- Size: `36,951` bytes
- SHA-256: `82420750B70B2D46D421CF872E885B2CF9C034DA427AF23B452A16D7FC7E5B5E`
- Format header: `ubx-mini\0`
- Version: `1`

The proprietary source file remains an external fixture under `tmp/` and is not committed.

## Corroborated fields

| Field | Encoding | Evidence |
| --- | --- | --- |
| Integers | signed LE32 | Vendor `ByteConverter.java`; every decoded root/section length matches the fixture size |
| Root | total length, 9-byte header, version, pages, events | Vendor `UbxFlow.java`; fixture offsets `0`, `4`, `13`, `17`, `36939` |
| Sized sections | length, duplicate length, count, sized children | Vendor `UbxFlow`, `Page`, `Block`, `MotionGroupLayer`; all nested fixture boundaries consume exactly |
| Motion time | `duration = timeScale * time` | Vendor `UbxFlowHelper.java`; fixture `100 * 465 = 46,500 ms` |
| Motor layers | type `7` arms, type `8` legs, type `6` head | Vendor `ActionScanUtil.java`; fixture contains type `7` and `8` |
| Motor record | repeated `(motorId, angle)` LE32 pairs | Vendor `ActionScanUtil.java`; fixture type `7` uses IDs `1..4`, type `8` uses IDs `5..10` |
| Motor bounds | IDs `1..14`; `-1` means absent | Vendor `ActionScanUtil.java` |
| Frame/group time | group start/end and frame run/halt LE32 | Vendor `MotionGroup.java` and `Frame.java`; all fixture timelines are monotonic |
| End marker | events section consumes exact EOF | Vendor `UbxFlow.java`; fixture events length `8`, count `0` |
| Checksum/authentication | absent in UBX v1 | Vendor parser/serializer contains no checksum, CRC, digest or authentication field; exact EOF leaves no hidden trailer |

## Exact fixture layout

- Root: total `36951`; pages total `36918`; one page; events total `8`, zero events.
- Page: two ports, two lines, one block.
- Motion block: time layer plus leg and arm motor layers.
- Legs: 22 groups, 124 frames, IDs `5..10`.
- Arms: 22 groups, 122 frames, IDs `1..4`.
- Each arm frame stores four `(motorId, angle)` pairs and preserves its final opaque LE32 word.

## Codec policy

- Parse every size/count through a bounded slice and require exact consumption.
- Reject unsupported version/header, truncation, overflow, mismatched duplicate/inner lengths,
  invalid count, motor ID/angle, invalid or non-monotonic time, and trailing bytes.
- Preserve the original byte array and emit a defensive copy for no-op serialization.
- Preserve valid opaque layer/event bytes; do not rebuild them with the decompiled vendor serializer.
- No checksum is recomputed because UBX v1 has no checksum/authentication field.
- Phase 01 never plays a generated file on hardware.

## Phase 02 timing note

The source gait uses complete 22-tick cycles at `100 ms/tick`. Exact `30,000 ms` is not a
complete-cycle boundary. The nearest complete action with intro/outro is `30,600 ms`; this must
be explicitly accepted before Phase 02 hardware work.
