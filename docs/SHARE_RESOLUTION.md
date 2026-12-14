# Share resolution: frozen build, frozen report, no writes

This document records the fixture-scoped share-resolution slice for
[Android #118](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/118):
what the delivered code proves, how its tests were run and labelled, what waits
on other issues, which owner decisions still shape its provisional parts, and
the two stated limits of its no-write proof. The slice lives in
`core/src/main/kotlin/ai/pickyour/core/preview/`, with its tests in
`core/src/test/kotlin/ai/pickyour/core/preview/`. Code facts below were
measured at base commit `64a8835d7fde9d5b27fadfb8eefa40040fe3ac6c`; line
counts and test counts are of the tree with this change.

Seven code files were delivered, plus this record; no existing file was edited:

| file | lines |
| --- | --- |
| `core/src/main/kotlin/ai/pickyour/core/preview/ShareRefusal.kt` | 15 |
| `core/src/main/kotlin/ai/pickyour/core/preview/ShareBuildResolver.kt` | 34 |
| `core/src/main/kotlin/ai/pickyour/core/preview/ShareEvaluationBinding.kt` | 73 |
| `core/src/main/kotlin/ai/pickyour/core/preview/ShareResolutionView.kt` | 29 |
| `core/src/test/kotlin/ai/pickyour/core/preview/ShareBuildResolverTest.kt` | 52 |
| `core/src/test/kotlin/ai/pickyour/core/preview/ShareEvaluationBindingTest.kt` | 134 |
| `core/src/test/kotlin/ai/pickyour/core/preview/ShareResolutionViewTest.kt` | 82 |

Related reading: the [frozen v1 consumer
baseline](CONTRACT_ADOPTION.md), the [local snapshot
archive](LOCAL_SNAPSHOT_ARCHIVE.md), and the [data inventory and threat
model](security/DATA_INVENTORY_AND_THREAT_MODEL.md) (F06 public share token and
projection, T04 enumerated or leaked share).

## What the slice proves

The slice proves three cases. Every test was watched red once by a deliberate
break, and every break was restored immediately after.

### Resolve a frozen build

`ShareBuildResolver.resolve` maps the build decoder's four outcomes
(`core/src/main/kotlin/ai/pickyour/core/contracts/FrozenBuildSnapshot.kt:128-133`)
onto a closed result: `Decoded` becomes `ShareBuildResolution.Resolved` carrying
`ResolvedBuildIdentities` — the build's `id` and `revision`
(`FrozenBuildSnapshot.kt:106-107`) plus the existing `FrozenBuildLocks`;
`InvalidInput`, `UnsupportedVersion` and `SchemaMismatch` become typed
`Rejected` values. A refusal is returned, never thrown. A wrong `buildId` or
`buildRevision` is `BUILD_MISMATCH`, not `LOCK_MISMATCH`: identity fields are
not members of the shared lock list (`FrozenBuildSnapshot.kt:48-57` has six
fields, none of them an identity field), so a report describing a different
build asks a different question with a different owner action. An absent
`pricebookId` stays absent and is never filled from current data
(`ShareBuildResolverTest.kt:29-34`). Five tests cover this case.

### Bind a frozen historical report to it

`ShareEvaluationBinding.bind` compares seven values against the resolved build,
in a fixed order — identity first (`buildId`, `buildRevision`), then the five
shared lock fields (`catalogSnapshotId`, `rulesetId`, `rulesetVersion`,
`dependencyGraphId`, `dependencyGraphRevision`). A differing identity yields
`BUILD_MISMATCH`; any differing lock field yields `LOCK_MISMATCH`; all seven
equal yields `Bound`. `pricebookId` is not comparable: the report carries no
`pricebookId` field (`core/src/main/kotlin/ai/pickyour/core/contracts/FrozenEvaluationReport.kt:54-70`),
so only the five shared fields can be lock-compared. A `null` report yields
`REPORT_MISSING` and is never synthesized from current data
(`ShareEvaluationBinding.kt:38`). The report decoder's outcomes map onto the
same closed refusal list (`FrozenEvaluationReport.kt:76-81`). `requested`
returns `ShareEvaluation.Requested`, a distinct type carrying no
`FrozenEvaluationReport` at all, so a reevaluation can never hold a historical
result's evidence. Seventeen tests cover this case, including seven
per-field mismatch cases, each pinned by its own test.

### View without writing

`ShareResolutionView` is the façade: its only inputs are two `InputStream`s, so
it takes no writer, no store, no `Path` and no `File`, and it holds no fields —
it cannot reach a draft store, a snapshot archive or an artifact cache by
construction. The caller owns both streams: the view reads them and never
closes them, since closing a caller's stream is itself a side effect nobody
asked for. The no-write property is proved by static reflection over the
public surface (`ShareResolutionViewTest.kt`): every public method parameter,
return type, constructor parameter and declared field type of the ten new
classes is swept against an exclusion set — the seven repo writer, cache and
draft types, plus `java.io.OutputStream`, `java.io.Writer`,
`java.nio.channels.FileChannel`, with `Path` and `File` excluded as parameter
types. The three service classes declare no instance fields. Two tests cover
this case.

## Test results are labelled JVM only

Every test result in this slice is labelled **JVM** only. The tests are JUnit 5
on the `:core` Gradle module; the runs were offline, with no network. No result
here was produced on a device, an emulator, an installed app, or in production;
none of those was run. The green counts of record are 5/0 for the resolver
tests, 17/0 for the evaluation-binding tests, and 24/0 cumulative across the
three classes — all JVM, with one JUnit XML folder per run. The whole
`:core:test` suite was run against the base commit and against the base plus
the delivered files: 8,480 tests with 0 failed on the base (159 classes), and
8,504 tests with 0 failed with the delivered files (162 classes), so the delta
is exactly the three new classes and their 24 tests. Each deliberate break was
watched red exactly as predicted and then restored. What
was not run: device or emulator tests, installed-app runs, production runs, and
any networked resolution.

## What waits on #95, #50 and #40

Real shares, the redacted projection and publication events are out of scope
here. All three wait on [#95](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/95),
[#50](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/50) and the
[research #40](https://github.com/Pick-Your-AI/pick-your-ai-research/issues/40)
contract route. The share token and projection threat context is recorded in
the [data inventory and threat model](security/DATA_INVENTORY_AND_THREAT_MODEL.md)
(F06, T04); this slice delivers the resolution mechanics only, not a share
service.

## The shared lock list vs #123

`FrozenBuildLocks`
(`core/src/main/kotlin/ai/pickyour/core/contracts/FrozenBuildSnapshot.kt:48-57`)
is the one declaration of a frozen build's pins that this slice reads. The
fork work in PR #799 is merged: `BuildForkLock`
(`core/src/main/kotlin/ai/pickyour/core/drafts/BuildFork.kt:25-32`) names the
six lock declarations by their `locks.*` paths and fills each from the same
`FrozenBuildLocks` fields (`BuildFork.kt:242-248`), so the two do not keep
competing copies of the data (see the [issue
snapshot](proposals/issues-snapshot.md) for
[#123](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/123)). They
differ in purpose: the fork's six-lock set is a policy input for what a fork
keeps, while this slice's binding compares the five fields a frozen evaluation
report also carries (catalog snapshot id, ruleset id, ruleset version,
dependency graph id and dependency graph revision); the report has no
pricebook id
(`core/src/main/kotlin/ai/pickyour/core/contracts/FrozenEvaluationReport.kt:54-70`).
Whether the two sets should reference each other is left to the owner of #123
and the maintainers; this slice changes neither.

## Four provisional items

Four items are provisional, each shaped by one owner question (Q1–Q4):

- **`ShareRefusal`'s wire form** (Q4: do refusal states travel in the share
  envelope, or stay client-side). The six `encoded` strings
  (`ShareRefusal.kt:8-15`) are chosen for this slice only; an owner answer
  could rename, split or remove them.
- **Which fields a public projection redacts** (Q3: the share policy's
  redaction rule set). This slice exposes identities, not a redacted
  projection; the rule set decides what a real share may carry.
- **Where new code registers** (Q1: code home). The slice registers under the
  preview module (`modules.toml`, `[module.core.preview]`); a maintainer
  answer could move it.
- **Who owns #50 and #95** (Q2). Not a code question, but it gates when real
  shares, the redacted projection and publication events can start.

## Note: the shape of the bound result

The bound result wraps its evaluation rather than exposing it bare:
`Bound(val evaluation: ShareEvaluation.Historical)`
(`core/src/main/kotlin/ai/pickyour/core/preview/ShareEvaluationBinding.kt:33`).
A reader wanting the historical report reaches it through that property, not
through the resolution. The binding tests pin the shape: they read the wrapped
value at
`core/src/test/kotlin/ai/pickyour/core/preview/ShareEvaluationBindingTest.kt:44-45`,
and cast the bound result to `ShareEvaluationResolution.Bound` at `:130` and
check it is `ShareEvaluation.Historical` at `:131`.

## The two limits of the no-write proof

The no-write property is proved by static reflection over the public surface,
and that proof has two stated limits. Reflection sees method parameters,
return types, constructor parameters and declared field types. It **cannot**
see a write through a static field or a global. It **cannot** see a writer
reached through a generic type parameter after erasure, because `getMethods()`
yields erased types. Neither limit is claimed closed by this slice; both are
stated in the `ShareResolutionView` KDoc
(`core/src/main/kotlin/ai/pickyour/core/preview/ShareResolutionView.kt:10-14`)
and remain open for any future writer-shaped addition.

## What this record is not

This is a fixture-scoped resolution slice on synthetic contract examples, not a
share service, not a redacted projection, and not production acceptance. The
fixtures are the bundled synthetic examples under `contracts/v1/examples/`;
the [frozen v1 consumer baseline](CONTRACT_ADOPTION.md) governs what those
fixtures may and may not prove. The work remains open until the owner answers
above land and the deferred criteria in #95, #50 and the #40 contract route are
delivered and reviewed.
