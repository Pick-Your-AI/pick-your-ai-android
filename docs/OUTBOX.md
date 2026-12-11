# Durable outbox for queued writes (#105, local layer, provisional)

This is the local half of queued mutations and reconciliation: a durable outbox record, retry of the
same operation identity, and classification of responses into synchronized, pending and conflict with
a durable receipt. It is **disabled by default**, **never networked** and **provisional**: several
owner decisions are open (listed below), so every behaviour that depends on them is a default that may
change. It claims no server, device, installed or production result; its tests run on the JVM against
fixtures only, and process death is **simulated** by closing a store and opening a new instance on the
same directory.

## What exists

- `RemoteWrites` (`DISABLED` is the default). With the default, `DurableOutbox` answers `Disabled` to
  every call and does not touch the store; a never-written `FileOutboxStore` creates nothing on disk.
- `OutboxRecord`: build id, operation kind (`CREATE` or `REPLACE`), local revision, expected server
  revision, the candidate build bytes exactly as queued, their SHA-256, state, attempt count and status,
  and the outcome fields. The stable idempotency key (`operationId`) is generated once at enqueue,
  stored, and never replaced.
- `OutboxStore`: compare-and-swap storage of a whole snapshot, with `InMemoryOutboxStore` (tests, pure
  logic) and `FileOutboxStore` (JVM files). The file store installs every snapshot through
  `VerifiedArtifactCache` (staged file synced, atomic rename, pointer swap, directory sync), takes one
  transaction lock, and verifies that every written snapshot decodes back to an equal one.
- `OutboxEnvelope`: private local format 1. Strict key sets, exact types, consistent field combinations,
  payload hash check, bounded size. Unsupported or damaged data blocks writes and its bytes are kept.
- `OutboxReconciler` (pure) and `DurableOutbox` (facade): per-build serialization, attempt marks stored
  before a delivery is handed out, classification of responses, receipts, and `evaluableRevision`.

## States

| State | Meaning | Delivered again? |
| --- | --- | --- |
| `PENDING` | Stored, not yet resolved. A timeout, transport failure or server error leaves it here, with the same key. | Yes, if it is the first unresolved record of its build. |
| `SYNCHRONIZED` | An acknowledgement for exactly `expected + 1` was durably stored; a receipt number was spent. | No. |
| `CONFLICT` | A revision conflict or an invalid-payload rejection was durably stored, with a receipt. The local bytes are kept unchanged. | No. Later writes of the same build are held, never sent. |

Rules in short: a write is based on server revision N and carries candidate revision N + 1; a later
write of a build must be based on exactly N + 1 of its predecessor and have a larger local revision; only
the first unresolved record of a build may be delivered or resolved; a response for an unknown key, for
a later record while an earlier one is open, or with a different revision changes nothing; a repeated
identical acknowledgement is ignored; `evaluableRevision` is read from the store each time, so an
acknowledgement that was not durably stored never advances it.

## Limits (all provisional)

- `MAX_RECORDS` = 64, `MAX_PAYLOAD_BYTES` = 262,144, `MAX_KEY_LENGTH` = 128.
- `MAX_SNAPSHOT_BYTES` = 8 MiB. Arithmetic: 64 records of up to 256 KiB, carried as base64 (4/3 of the
  size), is about 21 MiB at the extreme, so the draft store's 1 MiB bound cannot hold it; real build
  payloads are far smaller, and 8 MiB is a ceiling, not a target.
- Capacity: when 64 records are stored, only an acknowledged record that is not the latest acknowledged
  one of its build is pruned (oldest receipt first). Pending and conflicted records are never pruned; if
  nothing can be pruned the next write is refused.
- Retention of the file store: the cache never evicts, so each write adds one immutable snapshot file.
  `FileOutboxStore.RETENTION` allows 1,024 files and 64 MiB. At that limit a write returns
  `LIMIT_EXCEEDED` and **nothing is discarded or overwritten**: a pending mutation is never silently
  dropped. Compaction would need a cache change and is an open question.

## Open decisions (defaults are provisional)

1. Whether remote writes are selected at all, and the authorization model for guests.
2. The shape and scope of the idempotency key on the server (built: random, generated once, stored).
3. What the server answers when it sees a key again (built: the original answer, replayed).
4. Where a conflict response carries the current server revision (built: a plain number in the response).
5. What a user does after a conflict (built: the layer only preserves the work and stops).
6. Whether suspended authority needs its own state (built: three states only; no authority handling).
7. Retention numbers above, and how long an acknowledged receipt is kept.

## Not built

Ownership and capability validation on delivery, suspension on revoked authority or expired
authentication, reconciliation with a real server, any transport, scheduling or background work, user
interface, Android storage, and any conflict resolution. The frozen v1 contract is unchanged.
