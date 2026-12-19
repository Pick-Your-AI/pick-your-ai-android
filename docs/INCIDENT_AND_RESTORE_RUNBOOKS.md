# Android incident and restore runbooks — paper procedures

Status: paper runbooks for the Android side of issue #92 (Android 17.02: Incident
and restore drills). Baseline: commit `c948b709163d25cd4b42e8a562ab9be6ada50409`.
These procedures are written for their owners to execute; nothing here instructs
anyone to run a production action. Every rehearsal described is a paper rehearsal
and earns a paper label — never device, installed or production.

Scope note: the receiving record's home repository is owner question Q6 and is not
decided here; these runbooks are a separate document and do not depend on it. The
record stays a draft until the owners answer Q6.

## 1. Bad app release: halt, staged-rollout stop, rollback

What this repository provides today (measured at `c948b709`):

- The release build variant is disabled: `preview/build.gradle.kts:34` sets
  `beforeVariants(selector().withBuildType("release")) { it.enable = false }`. The
  repository produces only the synthetic preview build (versionCode 1,
  versionName "0.0.1-synthetic", `preview/build.gradle.kts:20-21`;
  minSdk 26 (`preview/build.gradle.kts:18`) and targetSdk 35 (`preview/build.gradle.kts:19`)).
- Staging and production are refused at build time: `preview/build.gradle.kts:9`
  throws "Android real-data configuration is unavailable ... required by #35/#57."
- The client has a fail-closed environment-admission gate, not a kill-switch:
  `core/src/main/kotlin/ai/pickyour/core/configuration/ClientEnvironmentAdmission.kt:24`
  fixes the accepted applicationVersionCode to 1, and `:80` rejects an
  APPLICATION_MISMATCH when the supplied version code differs; `:62` refuses
  staging/production as REAL_ENVIRONMENT_UNCONFIGURED. This admits a build into the
  preview profile; it does not halt, roll back or force-update an installed build.
- The deployment manifest is a recorded contract, not an executable mechanism:
  `core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt:18-20`
  defines FrozenRolloutStrategy (canary, blue_green, rolling, manual), `:23`
  includes a ROLLED_BACK status, and `:53` carries a rollbackArtifactUri. But `:26`
  states the approver reference and decision "are not verified authority," `:36-39`
  states the manifest works "without report lookup, approval verification or
  deployment behavior," and `:74` states "No URI is opened, reference resolved,
  approval authenticated or operation requested."

Measured fact: this repository provides NO client-side mechanism to halt a released
build, stop a staged rollout, enforce a minimum version, force an update, or roll
back an installed build. The halt / staged-rollout stop / rollback for a build
already installed lives in the store console and with the release owner, not in
this repository.

Procedure (for the release owner and store-console operator; paper rehearsal only):

1. On suspicion of a bad release, the release owner identifies the affected build
   by versionCode and the rollout strategy recorded in the deployment manifest
   (`FrozenDeploymentManifest.kt:18-20`).
2. The halt is executed in the store console (pause the rollout / withdraw the
   listing), which is outside this repository. The client cannot do this; it has no
   kill-switch (measured above).
3. A staged-rollout stop is the store console pausing the staged percentage; the
   client sees no change because it does not poll a rollout pointer.
4. Rollback of an installed build is not automatic: criterion 92.3 notes "the
   inability to automatically downgrade installed apps." The rollbackArtifactUri
   (`FrozenDeploymentManifest.kt:53`) is a recorded pointer the client never opens
   (`:74`). Recovery of an installed build is a user-driven reinstall or a future
   store mechanism, not a client action here.
5. Record the outcome, the artifact/commit, and the gaps. Recovery authority, the
   acceptable data-loss objective and the rollback authority are owner questions
   (section 5), never decided here.

What waits: a live exercise, any store-console action, and any production access.
These are out of scope and wait on their owners.

## 2. Superseded pinned catalog, rule set or price book

What this repository provides today (measured at `c948b709`):

- The pin resolver resolves an exact pin only:
  `core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt:27`
  states a read callback supplies "exact local bytes only, never its active pointer
  or a latest-version match," and `:80` returns EXACT_VERSION_MISSING when the
  exact id+version is absent. There is no silent substitution of a newer version.
- Retained bytes are hash-verified before use: `PreviewCatalogPinResolver.kt:59-61`
  recomputes SHA-256 and rejects a HASH_MISMATCH; `:70` requires schema_version
  "1.0.0" else UNSUPPORTED_SCHEMA; `:88` caps the snapshot at 1 MiB
  (`MAX_BYTES = 1_048_576`).
- The user sees a specific message per problem:
  `preview/src/main/kotlin/ai/pickyour/android/preview/CatalogPinRecovery.kt:126-138`
  maps each PreviewCatalogPinProblem to a distinct string resource (e.g., `:132`
  EXACT_VERSION_MISSING -> catalog_pin_version_missing). The dialog is read-only
  exact-pin inspection (`:13`).
- The frozen pins are immutable recorded contracts: FrozenCatalog.kt,
  FrozenRuleset.kt, FrozenPricebook.kt, FrozenSelection.kt (core/contracts) record
  catalog, rule-set, price-book and selection state; they are not mutated by the
  client.

Measured fact: when a pinned catalog/rule-set/price-book version is superseded or
withdrawn, the client reports the exact pin as unavailable (with a specific
message); it does not fall back to a latest version, and it has no mechanism to
learn of a withdrawal beyond failing to resolve the exact pin.

Procedure (paper rehearsal only):

1. When a pinned version is superseded or withdrawn, the resolver returns
   EXACT_VERSION_MISSING (`PreviewCatalogPinResolver.kt:80`); no newer version is
   substituted (`:27`).
2. The recovery dialog shows the specific message for that problem
   (`CatalogPinRecovery.kt:126-138`), e.g., catalog_pin_version_missing.
3. The user is not offered a silent latest-version fallback; any fallback would be
   a new behavior requiring disclosed, rights-checked publication rules (owner
   question Q5, section 5).
4. Record the outcome and the gaps. Whether the client should fall back to a latest
   version is owner question Q5, never decided here.

What waits: real-data publication and expiry rules (gated by #50) and any
rights-checked fallback behavior.

## 3. Compromised data touching the client

What this repository provides today (measured at `c948b709`):

- The client manages no keys or credentials: a scan of `core/src/main` and
  `preview/src/main` finds no keystore, credential, encryption or secret handling
  (the only "token" matches are model context tokens;
  `core/src/main/kotlin/ai/pickyour/core/evaluation/ReferenceSelectionContext.kt:8`
  states "no ... credential references"). Measured fact: there are no app-managed
  keys to revoke in this repository.
- Stored drafts are bounded and deletable, but deletion is not erasure:
  `core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt` stores private
  local envelopes through the atomic artifact cache, bounded by `MAX_BYTES =
  1_048_576` (1 MiB, `LocalDraftStore.kt:291`) and `MAX_HISTORY = 128` (`:292`). There is no
  artifact-eviction policy or aggregate disk quota, and "successful deletion does
  not promise forensic erasure or removal of external copies."
- Backup and data extraction are disabled in the preview app:
  `preview/src/main/AndroidManifest.xml:2-4` sets allowBackup="false",
  fullBackupContent="false", a dataExtractionRules file and
  usesCleartextTraffic="false". Measured fact: a backup/restore drill is not
  exercisable in this repository, and there is no cloud-backup copy of private
  drafts to restore.
- The threat model bounds what app controls can promise:
  `docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md` states "A compromised/rooted
  device or a recipient's copied export cannot be made trustworthy by app
  controls," and boundary B2 requires "no silent reset on corruption."

Measured fact: the compromised-data procedure can describe what the app can do
(delete suspect drafts, refuse to substitute, report unavailability) and cannot do
(forensic erasure, key revocation, remote wipe — none exist here).

Procedure (paper rehearsal only):

1. On suspicion that stored drafts are compromised, the user deletes the suspect
   drafts through the app's draft deletion (LocalDraftStore). Deletion is bounded
   (`MAX_BYTES`, `MAX_HISTORY`) and does not promise forensic erasure.
2. The app refuses to substitute a suspect pin (section 2) and reports
   unavailability; it does not silently reset (threat-model boundary B2).
3. There are no app-managed keys to revoke and no remote wipe; these are outside
   the client (owner questions Q1, Q3, section 5).
4. Record the outcome and the gaps. The data-loss objective and recovery authority
   are owner questions (Q1, Q3), never decided here.

What waits: backup/restore (gated by #89/#107), service outage handling, and any
live exercise. Out of scope here.

## 4. Existing drill pattern followed

The repository already records one security-response exercise:
`docs/security-response/exercises/2026-10-19.json` (status passed; a local
synthetic secret-removal rehearsal exercising `scripts/exercise_security_response.py`
and `scripts/check_secrets.py`). Its limitations state "This rehearsal does not
complete Android #69 or operational response readiness." These #92 runbooks follow
that record's shape (conclusion, disposition, fixture, limitations, observations)
and claim no more than a paper rehearsal earns.

## 5. Owner questions (never decided here)

- Q1 Recovery authority — who may order a release halt or rollback? Options: the
  release owner alone; a security+owner pairing (the deployment manifest
  distinguishes SECURITY, OWNER, FINANCE, COMPLIANCE approval scopes,
  `FrozenDeploymentManifest.kt:14-16`); or a named incident commander. The
  manifest records an approver reference but states it "is not verified authority"
  (`:26`).
- Q2 RPO / RTO — recovery point and recovery time objectives for a backup restore.
  Options: zero loss with immutable history; bounded loss (the draft store retains
  128 history entries, `MAX_HISTORY` at `LocalDraftStore.kt:292`); or
  service-defined. Backup is disabled in the preview app
  (`preview/src/main/AndroidManifest.xml:2`), and flow F09 is gated by #89/#107.
- Q3 Data-loss objective — how much suspect data may be lost when a draft or pin is
  withdrawn. Options: retain until explicit delete; purge on suspicion (the store
  has no eviction policy or aggregate quota, so a purge would be new behavior); or
  leave to the user. Deletion "does not promise forensic erasure or removal of
  external copies"; the envelope bound is `MAX_BYTES` at `LocalDraftStore.kt:291`.
- Q4 Rollback authority for an installed build — who can halt or roll back a build
  already on a device. Options: the release owner via the store console; the
  distribution partner; or no automatic path (the client has no rollback mechanism,
  `preview/build.gradle.kts:34`, and criterion 92.3 notes "the inability to
  automatically downgrade installed apps"). `FrozenDeploymentManifest.kt:53`
  records a rollback URI but `:74` states no URI is opened or operation requested.
- Q5 Superseded-pin policy — should the client fall back to a latest version when an
  exact pin is superseded, or keep reporting unavailability? Options: keep the
  measured behavior (report EXACT_VERSION_MISSING, no substitution,
  `PreviewCatalogPinResolver.kt:27`/`:80`); or add a disclosed, rights-checked
  fallback (new behavior, needs #50 publication/expiry rules).
- Q6 The record's home repository — where does the #92 receiving record live?
  Options: the website repository `Pick-Your-AI/pickyour.ai`, as issue :51 states;
  or this repository by a decision of the kind ADR 0009 made for #33's record
  (`docs/decisions/0009-android-33-acceptance-record.md`). Until the owner answers,
  the record is a draft.

## 6. What these runbooks do NOT do

- They do not instruct anyone to run a production action; procedures are written for
  their owners.
- They do not decide any owner question (section 5).
- They do not claim a client-side halt, rollout-stop, rollback, key-revocation or
  remote-wipe mechanism; the measurement finds none, and none is proposed as
  decided.
- They do not touch a running system, a store listing, production configuration or
  a live exercise.
- They do not change the frozen v1 contracts, the pinned foundation inputs, CI,
  `AGENTS.md` or `modules.toml`.