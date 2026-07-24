# Phase 02 — Relay publisher session broker

## Goal

Extend `pc-relay` without changing movement WebSocket routes.

## Contract

- `POST /api/trtc/publisher/start` with authenticated `{robotSerial,publisherUserId}` →
  `{sessionId,generation,robotSerial,roomId,publisherUserId,publisherUserSig,expiresAt}`.
- `GET /api/trtc/publisher/session?robotSerial=...` → active metadata or `204` (never private key).
- `POST /api/trtc/publisher/{sessionId}/heartbeat` and `/stop` are generation-checked and idempotent.
- `POST /api/trtc/publisher/request-start` with `{robotSerial}` creates an authenticated pending
  start command for the dedicated camera control path; it never writes a movement frame.
- `GET /api/trtc/publisher/command?robotSerial=...` (Android relay key) returns one pending
  `start`/`stop` command with an acknowledgement token or `204`; commands expire and are
  generation-bound.
- `POST /api/trtc/publisher/command/{token}/ack` acknowledges delivery. Dequeue is at-least-once
  with token/generation idempotency, so a retry cannot start a second publisher.
- Existing `/api/trtc/credential` remains viewer-only; viewer credentials use a distinct UserID and
  are issued only for the active robot-scoped room.

## Work and acceptance

Implement an in-memory robot-scoped single-publisher manager with TTL (10–15 s heartbeat), monotonic
generation, positive room allocation, expiry cleanup, authenticated/idempotent starts, and redacted
structured logs. Tests cover concurrent starts per robot, stale heartbeats/stops, expiry, restart,
invalid IDs, configured/default robotSerial behavior, pending start delivery/ack retry, viewer
credential expiry, and secret absence in responses/logs. For the single-robot demo the relay may
use one explicitly configured `ALPHA_ROBOT_SERIAL`; otherwise every request must provide and match
the serial.
