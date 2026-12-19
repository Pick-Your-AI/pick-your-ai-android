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

Numbers marked "measured" were printed by a test run in the contributor's pinned build environment
(builder image, network disabled) on the example build of the frozen contract.

- `MAX_RECORDS` = 64, `MAX_PAYLOAD_BYTES` = 262,144, `MAX_KEY_LENGTH` = 128.
- `MAX_SNAPSHOT_BYTES` = 8 MiB. Arithmetic: 64 records of up to 256 KiB, carried as base64 (4/3 of the
  size), is about 21 MiB at the extreme, so the draft store's 1 MiB bound cannot hold it. Measured: a
  snapshot holding one example-build record is 14,556 bytes, and one holding 64 of them is 927,969 bytes
  (about 0.9 MiB), so 8 MiB is a ceiling that realistic payloads do not reach. It binds only for payloads
  near the maximum: 23 records of 256 KiB fit (measured), the 24th is refused with `LIMIT_EXCEEDED`.
- Capacity: when 64 records are stored, only an acknowledged record that is not the latest acknowledged
  one of its build is pruned (oldest receipt first). Pending and conflicted records are never pruned; if
  nothing can be pruned the next write is refused with `LIMIT_EXCEEDED`.
- Retention of the file store: the cache never evicts, so each write (enqueue, attempt mark, resolution,
  and every retry) adds one immutable snapshot file. `FileOutboxStore.RETENTION` allows 1,024 files and
  64 MiB. Both are LIFETIME ceilings of one store directory, not a rate: nothing is removed until a
  compaction exists. For realistic snapshots the byte limit binds long before the file limit: measured,
  a store holding up to 64 example-build records took 55 complete operations (enqueue, attempt,
  acknowledgement) and 165 snapshot files, about 64 MiB, before it refused a write.
- What a full store does. A file that cannot be added is a refusal, and **nothing is discarded or
  overwritten**: a pending mutation is never silently dropped, and the stored snapshots stay readable.
  Left alone, the refusal would land on the first write that does not fit, and that could be the
  acknowledgement of a record already sent. So the facade keeps room to finish old work, apart from room
  for new work:
  - `enqueue` is admitted only while the store can still take its own write plus one attempt mark and one
    resolving write for every pending record, the new one included (`OutboxStore.capacity()`; for the file
    store, the retention left counted the way the cache counts it). Otherwise it answers
    `Invalid(STORE_FULL)`. Nothing is stored and nothing is discarded.
  - `enqueue` is also refused with `Invalid(LIMIT_EXCEEDED)` when the new snapshot would not fit under
    `MAX_SNAPSHOT_BYTES` minus `ACK_MARGIN_BYTES` (8 KiB: resolving a record grows it by under 128 bytes,
    and 64 x 128 bytes = 8 KiB), so a stored record can always still be marked and resolved.
  - `apply` never checks capacity; it uses the whole budget. `markAttempt` checks the room first: a first
    attempt always fits (the reserve above covers it), but a retry must leave room to resolve every other
    unresolved record, so a retry that would spend it is refused with `Refused(NO_ROOM_TO_FINISH)` before
    anything is written.
  - The reserve covers one attempt mark and one resolution per unresolved pending record (records held
    behind a conflict are not counted). It does not cover a second attempt for the same record, which is
    what `NO_ROOM_TO_FINISH` guards.
  - The capacity report is advisory: it is read outside the cache's own install lock, so another writer
    of the same directory may use the room first. The cache's refusal stays the hard stop; then
    `markAttempt` answers `StorageFailed(LIMIT_EXCEEDED)` and `apply` answers `Unpersisted(LIMIT_EXCEEDED)`
    (for those two calls the reason can only mean no room in the store), the record stays pending, and the
    caller may try again after room exists.
- Measured with the room reserve, a store of up to 64 example-build records and a serial chain
  (enqueue, attempt, acknowledgement, one record at a time) still completed 55 operations on one store
  directory (165 snapshot files, 64 MiB) before `enqueue` answered `STORE_FULL`: the reserve costs nothing
  while nothing is pending. With records queued first, the reserve matters: without it, 64 records were
  queued and only 19 could be resolved before the 20th acknowledgement was refused and left unstored; with
  it, 42 records were queued, then `STORE_FULL`, and all 42 were attempted and resolved.
- The ceiling is therefore a count of operations per store directory, after which the file store refuses
  new work until a compaction is added. Whether to compact (for example by reclaiming superseded
  snapshots with the cache's existing current-value operation, which is not used here) or to choose other
  numbers is the maintainers' decision (open decision 7). This change does not discard anything and does
  not edit the cache.
- The record cap is also a lifetime cap on builds. Only a synchronized record that is not its build's latest
  acknowledgement is ever pruned, so once 64 builds each hold their latest acknowledgement, `enqueue` for a
  new build is refused with `LIMIT_EXCEEDED` until a compaction exists (open decision 7). A build whose head is
  in conflict accepts nothing new (`BLOCKED_BY_CONFLICT`), and its already queued successors, which can never
  be sent, are left out of the room reserved for work still to finish.

## Open decisions (defaults are provisional)

1. Whether remote writes are selected at all, and the authorization model for guests.
2. The shape and scope of the idempotency key on the server (built: random, generated once, stored).
3. What the server answers when it sees a key again (built: the original answer, replayed).
4. Where a conflict response carries the current server revision (built: a plain number in the response).
5. What a user does after a conflict (built: the layer only preserves the work and stops).
6. Whether suspended authority needs its own state (built: three states only; no authority handling).
7. The retention policy: the file-store ceiling above (compaction or other numbers), and how long an acknowledged receipt is kept.

## Not built

Ownership and capability validation on delivery, suspension on revoked authority or expired
authentication, reconciliation with a real server, any transport, scheduling or background work, user
interface, Android storage, and any conflict resolution. The frozen v1 contract is unchanged.
