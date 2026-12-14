# Compatibility register

## Purpose

This register records the supported app, API, contract and catalog versions, the SDK
dependencies, and the policy obligations that apply to the Android client. Each row
carries the source line it was measured from and the owner role responsible for
reviewing it.

It is a record, not a decision. Recording a value changes no value. Where platform
policy differs from a recorded value, the difference is recorded as a measured fact
with its source and the open decision named. It is not recorded as a defect, and it
carries no recommendation to change a value.

The toolchain pins are deliberate for this experiment (docs/REPOSITORY_SCOPE.md:10-11).
A newer release is not evidence that a pin is wrong.

Owner is a role. No row names a person.

## The register

Measured at commit c948b709163d25cd4b42e8a562ab9be6ada50409.

| Item | Current value | Source | Owner role | Review trigger | Status |
| --- | --- | --- | --- | --- | --- |
| Gradle distribution | 8.11.1 | gradle/wrapper/gradle-wrapper.properties:4 | repository maintainer | wrapper distribution change | measured |
| Wrapper jar SHA-256 | 2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046 | gradle/wrapper/wrapper.sha256:1 | repository maintainer | wrapper jar change | measured |
| Strict dependency verification | verify-metadata=true; 360 components, 2,630 lines | gradle/verification-metadata.xml:4 | repository maintainer | dependency graph change | measured |
| Kotlin | 2.1.20 | build.gradle.kts:9 | repository maintainer | Kotlin upgrade | measured |
| JVM toolchain | 21 | core/build.gradle.kts:2 | repository maintainer | JDK or toolchain change | measured |
| Kotlin jvmTarget | JVM_17 | core/build.gradle.kts:2 | repository maintainer | JDK or toolchain change | measured |
| Java release | 17 | core/build.gradle.kts:3 | repository maintainer | JDK or toolchain change | measured |
| Android Gradle Plugin | 8.9.2, preview only | build.gradle.kts:5 | release qualification owner | AGP upgrade | measured |
| Preview module inclusion | opt-in, -PandroidPreview=true | settings.gradle.kts:10 | release qualification owner | preview scope change | measured |
| Dependency locking | lockAllConfigurations | core/build.gradle.kts:16 | repository maintainer | lockfile policy change | measured |
| Gradle lockfile | 36 locked dependency entries (40 lines) | core/gradle.lockfile | repository maintainer | any dependency resolution change | measured |
| Python reference pins | 10 packages pinned on Python 3.12, hash-locked | requirements-contracts.txt, requirements-contracts.lock | contract lane owner | reference tooling change | measured |
| compileSdk and targetSdk | SDK 35 | docs/REPOSITORY_SCOPE.md:11 | release qualification owner | Play target API policy | measured; decision open: D2 |
| minSdk | minSdk 26 | docs/REPOSITORY_SCOPE.md:11 | release qualification owner | supported-device decision | measured; decision open: D1 |
| Frozen shared contracts | v1; contract_version 1.0.0; 43 files in the import manifest | contracts/v1/IMPORT_MANIFEST.json:3, docs/REPOSITORY_SCOPE.md:163 | contract lane owner | contract semantics change through the research contract lane | measured |
| Platform policy obligations | five obligations, official sources accessed 2026-10-19 | docs/PLAY_POLICY_REGISTER.md:3, :32-38 | support/operations owner | any policy refresh trigger | measured; decisions open: D1-D3 |

## Platform policy facts

These are measured facts, recorded with their source. Each names an open decision. None
is a defect and none recommends changing a recorded value.

- Play target API policy: since 2026-08-31, new mobile apps and mobile-app updates must
  target Android 16 / API 36 or later. The recorded compileSdk and targetSdk is 35.
  Source: docs/PLAY_POLICY_REGISTER.md:34. Decision open: D2.
- 16 KB page-size guidance: Play apps targeting API 35 or later on 64-bit devices
  require 16 KB support, and unsupported updates cannot be released from 2027-02-01.
  Source: docs/PLAY_POLICY_REGISTER.md:36. Decision open: D3.
- Minimum SDK is a separate decision from the target API. Raising the target does not
  imply raising minSdk to 36. The recorded API 26 minimum is an observed configuration,
  not an accepted support matrix. Source: docs/PLAY_POLICY_REGISTER.md:40-47.
  Decision open: D1.

## Bounds on this register

The recorded pins describe this experiment. They are not Play compliance and not a
qualified device matrix. Source: docs/REPOSITORY_SCOPE.md:10-11.

Supported product devices and fresh platform and store requirements remain separate
release qualification work. Source: docs/proposals/02-native-architecture.md:173-175.

Frozen shared contracts are preserved. New fields, semantics or endpoints require the
agreed versioning and affected-owner review through the research contract lane.
Source: docs/REPOSITORY_SCOPE.md:163.

## What this register is not

- It is not a support matrix. A recorded value is a measurement, not a commitment.
- It is not a release approval. No row grants release, store or production authority.
- It is not a change proposal. No row asks for a value to be raised or lowered.
- It does not replace the canonical policy register or the acceptance record.

## Pin review states

Keep observations at their measured revision separate from decisions. A **proposed**
version is a candidate, with its source and intended compatibility cells recorded; it
is not supported or installed merely because it appears here. A **verified** candidate
has reproducible, dated receipts showing successful checks for the exact candidate and
all required applicable cells, with no unresolved required cells. Retain failures and
gaps in the review record; unresolved failures or gaps leave the candidate proposed or
incomplete. Verification is evidence, not receiving acceptance or release authority.
A **superseded** pin remains identifiable with its earlier evidence, the
replacement and reason; supersession does not erase shipped-build provenance or imply
that old clients or saved records can migrate safely.

For each review retain the app/build, API, contract, catalog, rules and price versions,
SDK/toolchain and platform configuration, source revision, artifact and mapping references,
reviewer role, trigger, dated receipts, and unresolved cells. Record unknowns as unknown.
For a service or schema change, assess existing clients and saved records, including
read, migration, rollback and unavailable-version behavior; do not rewrite historical
pins or invent contract semantics. Consult the contract owners and accepted migration
fixtures before asserting compatibility.

### Fictional illustration (not product versions or evidence)

| Pin | State | Review record |
| --- | --- | --- |
| Example SDK A.1 | superseded | Example build X retained its A.1 artifact and mapping; A.2 is the proposed replacement. |
| Example SDK A.2 | proposed | Candidate source and intended test cells recorded; installed-release and migration receipts absent. |
| Example contract C.1 | verified | Fictional receipt R1 covers a named test matrix only; it does not establish product support. |

A proposed A.2 becomes verified only after its exact candidate and applicable matrix
have successful receipts and no unresolved required cells. Missing migration evidence
stays an explicit gap, even if a unit test passes. The example does not establish any
actual dependency update or shipped build.
