# Build fork preparation (partial #123)

This is the pure preparation layer for the local fork of [#123](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/123).
It turns one received frozen v1 Build document into a prepared local fork and **returns it**. It does not
persist anything, define any stored key name, open a library, fetch an artifact, resolve a share or touch an
account. It is partial evidence for #123, not its delivery: persistence, entry points, the receiving side
and account continuity wait on the decisions listed below.

It reuses the unchanged [Build reader](FROZEN_BUILD_BOUNDARY.md) and the existing draft types
([LOCAL_DRAFT_STORAGE.md](LOCAL_DRAFT_STORAGE.md)); the frozen contract is not edited.

## What it does

[BuildFork](../core/src/main/kotlin/ai/pickyour/core/drafts/BuildFork.kt) `prepare(source, context)` takes the exact received
bytes and a caller-supplied description of the receiving side, and returns one of:

| Result | Meaning |
| --- | --- |
| `Ready` | a new identity, draft content built only from fields the source states, lineage values, the permitted retained locks exactly as declared, a suggested title and a typed explanation list |
| `UnsupportedVersion`, `SchemaMismatch`, `InvalidInput(reason)` | the reader's own outcomes, one to one; no identity is minted |
| `NotRepresentable(code)` | valid frozen content that the local draft limits cannot hold; `code` is the draft layer's own reason (for example two active selections of one kind and role) |

The source array is copied on entry and never changed. Nothing is written to disk.

### What is carried

| Source field | Prepared fork |
| --- | --- |
| `objectives` | `DraftWorkload`, field for field; an absent optional field stays unanswered (never zero, never a default) |
| `selections`, `links` | `DraftSelections`, each item exactly as received |
| `name` | `suggestedTitle` only; a draft content has no title |
| `locks` | `retainedLocks`: the six declared values the caller's policy permits, as strings, exactly as declared |
| `policy`, `extensions` | not carried; listed as `NOT_CARRIED` when present |
| `owner_ref`, `lifecycle`, timestamps | not carried; the fork has a new local owner and history. Each is listed as `NOT_CARRIED` by path only, so the note list never quotes the owner reference, the lifecycle word or a timestamp |
| draft `objective`, `context`, `primaryModel`, optional tiers | stay empty: a Build states none of them and none is guessed |

### The explanation list

Every item the fork does not fully carry is named before it could become editable:

| Kind | When |
| --- | --- |
| `MISSING` | absent in the source (an optional objective, an absent pricebook lock) |
| `REDACTED` | the caller says the share policy withheld it (`objectives.<field>` or `selections.<id>`); a value present in the bytes is ignored |
| `DROPPED_WITH_SELECTION` | a link that was dropped only because one of its endpoint selections was withheld (`links.<id>`); the link itself was not withheld |
| `BELOW_MINIMUM` | after withholding, fewer than the two selections a frozen Build requires remain (`selections`); the draft can hold them, but it is not yet a representable Build |
| `UNAVAILABLE` | a pinned artifact (catalog snapshot, ruleset, dependency graph, pricebook) the caller does not hold at the pinned kind, id and version; the declared pin is kept as declared and is never replaced by a different one. It is reported only for a lock that is carried, on the id lock of the pin (`locks.ruleset_id`) |
| `NOT_CARRIED` | present but not carried: no draft field, or not permitted by the lock policy. A lock the policy excludes carries this note only |

Each lock gets at most one note: absent is `MISSING`; otherwise excluded by the policy is `NOT_CARRIED`; otherwise it is carried, and flagged `UNAVAILABLE` when its pinned artifact is not held.

### What "held" means

The caller describes the artifacts it holds as `HeldArtifact(kind, id, version)`. A ruleset pin is (id, ruleset version) and a dependency graph pin is (id, revision), so those two are held only when the id **and** the version or revision match as exact text; a catalog snapshot and a pricebook are pins by id alone and carry no version. The kind is part of the identity: an id held as one kind never satisfies a pin of another. A held artifact with a blank id, a missing version where one is needed, or a version where none applies is refused when it is built.

## Provisional defaults

These stand until the maintainers answer the open design questions, and are marked the same way in the code:

* **Identity (D1):** a fresh `draft-<UUID>` like a library duplicate, from an injectable source. The source Build is never the identity.
* **Lineage (D2):** source build id, source revision, SHA-256 of the exact received bytes, and an optional non-secret share identity supplied by the caller (refused when it has the shape of a link or a token, see below). These are values only; no stored key names are defined here.
* **Lock metadata (D3):** all six declared lock fields are retained unless the caller's policy narrows them.
* **Share identity:** refused when it contains a character outside letters, digits, dot, underscore and hyphen (the shape of a link), or when it is longer than 64 characters or has three dot-separated segments of ten or more URL-safe characters (the shape of a token). This is a shape check only: it cannot prove an identifier is not secret, so the caller remains responsible for passing a public identity.
* **Redaction markers:** supplied by the caller. A Build has presence and absence only, so a marker has to come from the share policy of the receiving side.

## Cases

All checks are JVM tests of `:core` on the synthetic frozen Build example. None uses a real share, an emulator or a device.
Label **J** throughout.

| Case | Test (`BuildForkTest`) |
| --- | --- |
| Fork the same bytes twice | forking the same bytes twice gives distinct identities and equal lineage; identity comes from the injected source |
| Lineage of the exact bytes and the share identity | lineage records the exact received bytes and the non secret share identity |
| Unsupported, invalid or oversized source | an unsupported invalid or oversized source is refused and mints no identity; valid frozen content the draft limits cannot hold is refused with the draft reason code |
| Declared fields carried exactly, nothing invented | every declared field is carried exactly and nothing is invented |
| Missing stays missing | an absent optional field stays unanswered and is explained |
| Withheld fields and selections | a field the share policy withheld is ignored even when the bytes carry a value; a withheld selection is dropped together with its links and the rest stays valid; withholding down to fewer than two selections is named |
| Unavailable artifact | a lock whose artifact is not held is explained and its declared pin is kept; a ruleset held at another version, a dependency graph held at another revision and an id held under the wrong kind are not held; each of the four pinned artifacts is matched exactly and on its own; a held artifact states its kind id and version consistently |
| One note per lock | a lock outside the permitted set carries exactly one note and it is not carried |
| Share identity shape | a share identity that looks like a link or a token is refused |
| Not guessed from someone else's cache | artifacts held for someone else change nothing about the fork |
| Lock metadata and policy | permitted lock metadata is reproduced exactly and the policy limits it |
| Source unchanged | the source bytes are never changed and no reference to them is kept |
| A field the draft has no room for | a declared field the draft has no room for is explained and never quoted |

Result of the focused run on the code in this change: 22 tests, 0 failures, 0 errors, both before the first and after the
last break. Each test was also watched failing: 38 deliberate breaks of `BuildFork.kt`, each applied alone to the
unmodified source, each turned exactly the tests predicted before the run red and no others (61 red results in all), and
every one of the 22 tests is red under at least one break. For the held-artifact match, a separate break drops each field
in turn (the ruleset version, the dependency graph revision, the kind, the id) and each is caught by its own test; a break
that notes an excluded lock as unavailable as well is caught by the one-note-per-lock test. The unmodified source was
rebuilt green before the first and after the last break.

The lineage hash was also checked against `sha256sum` of the example file, so the hex conversion is the canonical one
and not merely self-consistent between the test helper and the code.

## What waits

* **Persisting a fork** and the stored key names for its lineage (D2): the public on-disk format is not defined here.
* **The library seam** (the owner of the local library files): the only existing writers of copy lineage are internal to the library files, which this change does not edit.
* **Entry points** (D4): from where a fork can start, and how a fork relates to the library and the viewer.
* **Receiving a share** ([#118](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/118)): resolving, authorizing and redacting a share, and the states for revoked, expired, unavailable or offline shares. This layer only consumes what that work will hand it.
* **Account continuity** (D5): excluded for this baseline by the accepted account decision ([01.05](delivery/android/work-packages/01.05.md)); no pending-sync or synchronized states exist here.

## Limitations

* Synthetic input only; a real share, the real retained set and the real share policy do not exist yet.
* Redaction markers and the retained-artifact set are taken on trust from the caller; this layer verifies neither.
* The Build-to-draft mapping covers the fields in the table above; everything else is listed as not carried rather than converted.
* The identity is not checked against the library for collisions or capacity; that belongs to the persistence step.
* JVM results are not installed-app, device or production evidence.
