# Phase 00 — Canonical Source and Unchanged UBX SDK Gate

## Outcome

Record the exact launcher-built Android module, served web assets and relay process, then prove the
SDK accepts an unchanged copy of the system action. No format modification occurs in this phase.

## Work

1. Start from `W:\DevPool\alphamincamera\pc-relay\Alpha Camera Launcher.cmd` and trace every
   PowerShell/Gradle/relay child to the exact Git root, Android module, APK output, package/component,
   web document root and relay entrypoint.
2. Record absolute paths, Git HEAD and dirty state for the canonical worktree in `plan.md`. Mark
   every other matching tree `NO-EDIT`. No production source edit is allowed until this record
   replaces every placeholder in the plan.
3. Capture rollback baseline before installing anything: package/version/signature, running
   component, current APK path and SHA-256 or exact known-good build, system UBX SHA-256, and full
   pre-existing custom-action inventory. Rehearse the restore command without overwriting data.
4. Confirm the bundled SDK exposes custom list/play/named stop/global stop on the deployed APK.
5. Read and SHA-256 `/system/files/actions/move_forward_avatar.ubx`.
6. Copy the bytes unchanged to a uniquely managed name under `/sdcard/customize/actions` using a
   temporary file plus same-directory rename.
7. Confirm output hash equals input hash, refresh/list custom actions and record the SDK-derived ID.
8. With a spotter, start the unchanged custom copy once, stop it during playback, verify terminal
   state, then re-hash the system source and remove only the managed test copy.

## Tests and evidence

- A read-only script/test resolves exactly one canonical source tree and fails on unresolved
  placeholders, unexpected Git root/HEAD or an attempt to edit a `NO-EDIT` tree.
- Artifact record contains source path, size, SHA-256, custom path, SDK ID and timestamps without
  credential material.
- Log shows one custom play and both named/global stop attempts.
- System SHA-256 is identical before and after.

## Gate

Proceed only if canonical ownership and rollback are proved and the exact-byte copy is listed,
played and stopped. Block if app permissions, embedded IDs, filename rules or checksum behavior
remain unclear.
