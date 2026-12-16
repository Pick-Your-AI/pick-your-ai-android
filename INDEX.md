# Vocabulary index

Where this repository's vocabulary lives, and where each term family is defined.

The vocabulary for the Android planning client is defined in the frozen v1 contract bundle under `contracts/`, in the JSON Schemas under `contracts/v1/schemas/`, and in the Kotlin boundary types under `core/src/main/kotlin/ai/pickyour/core/`. The machine-readable index of primary definition files belongs in the Knowledge-Base repository (Pick-Your-AI/Knowledge-Base, `vocab/pick-your-ai-android.yaml`, added with this repository's hand-back); this file is the human-readable pointer to it.

## Term families and where each is defined

### Contracts and schemas

The JSON Schemas under `contracts/v1/schemas/` carry the enums, the field definitions and the component registry. There are 15 schema files:

- `build.schema.json` — a user-composed AI stack (Build), its lifecycle and link relations.
- `catalog-item.schema.json` — a versioned catalog entry (CatalogItem), tiers, workload, modality, deployment mode, accelerator and compute profile.
- `catalog-snapshot.schema.json` — a frozen, versioned catalog set (CatalogSnapshot).
- `common.schema.json` — shared primitives: money, entity references, provenance, verification status, secret references.
- `component-registry.json` — the controlled component-kind scheme (29 kinds) with tiers and activation rules.
- `cost-estimate.schema.json` — priced lines, coverage and cost method.
- `dependency-graph.schema.json` — typed edges between component kinds (requires, constrains, informs, produces).
- `deployment-manifest.schema.json` — proposed or approved deployment, approval decisions and rollout strategy.
- `evaluation-report.schema.json` — deterministic compatibility logic and report results.
- `event.schema.json` — domain events and their subject types.
- `pricebook.schema.json` — rates keyed to item, meter and region; billing meters.
- `quality-evaluation-run.schema.json` — independently measured quality runs and thresholds.
- `resource-estimate.schema.json` — version-pinned resource estimates and confidence grades.
- `ruleset.schema.json` — rules, severity and on-unknown behaviour.
- `selection.schema.json` — one chosen catalog item inside a build, with per-kind settings.

### Contract docs

The contract documents under `contracts/v1/docs/` explain the contracts in prose. There are 6:

- `AGENT_PROTOCOL.md`
- `COMPONENTS.md`
- `DEPENDENCIES.md`
- `IMPLEMENTATION_AGENTS.md`
- `IMPLEMENTATION_HANDOFF.md`
- `PRICING_AND_GATES.md`

### SQL reference

`contracts/v1/sql/postgres_reference.sql` is the reference schema for the `ai_builder` Postgres schema: 12 tables covering catalog snapshots, dependency graphs, rulesets, pricebooks, build revisions and heads, compatibility reports, resource and cost estimates, quality evaluation runs, deployment manifests and the event outbox.

### Baseline contract data

`contracts/v1/baseline/` carries the frozen baseline contract data: `core-ruleset.json` (45 rules) and `core-dependency-graph.json` (59 edges).

### Kotlin boundary types

The Kotlin boundary types under `core/src/main/kotlin/ai/pickyour/core/` are client boundaries, not new wire fields. The packages the vocabulary covers are placement, context, CD1 answer states, evidence, pricing and drafts. Their key files:

- `evidence/placement/` — placement roles, outcomes, reasons, coverage and memory records (`PlacementBindings.kt`, `PlacementResults.kt`, `PlacementMemoryRecords.kt`, `PlacementAnswers.kt`, `PlacementDeployment.kt`).
- `evidence/placement/context/` — the CD11 context-budget profile (`ContextValues.kt`, `Cd11ContextRecord.kt`, `ContextBudgetMath.kt`).
- `evidence/answers/` — CD1 answer states and the known-answer schema (`Cd1Answers.kt`, `Cd1Numbers.kt`, `Cd1ReferenceBudget.kt`).
- `pricing/` — recorded cost arithmetic and the pricebook adapter (`RecordedCostArithmetic.kt`, `RecordedPricebook.kt`).
- `drafts/` — local on-device saved plans and retained snapshots (`LocalDraftStore.kt`, `LocalSnapshotArchive.kt`, `SnapshotArchiveTypes.kt`).

### Repo notes

The `docs/` tree carries the planning notes, delivery records, decisions, evidence and proposals. `docs/BUILDER_STATUS_LANGUAGE.md` is the note that defines the CD1 answer states, evidence freshness and the compatible-option verdicts. The delivery work packages live under `docs/delivery/android/work-packages/`.
