# Deployment-mode requirement guidance

Partial [#112](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/112):
"Recompute needed/not-needed/depends-on-mode guidance after deployment changes
without deleting existing components or settings." This pure JVM Core slice adds
the guidance only. It does not close #112, move its canonical receiving record
(`08.02.md`), add a native screen or claim installed-device evidence.

## Authority

The frozen [component registry](../contracts/v1/schemas/component-registry.json)
gives each kind an `activation`. The frozen
[dependency contract](../contracts/v1/docs/DEPENDENCIES.md) defines them:
`non_api` applies where the mode is not pure `api`; `self_hosted` applies to
local-serving paths in `self_hosted` or `hybrid` mode. The guidance covers the
eight T1/T2 kinds in registry order. T0 and optional tiers keep their existing
foundation and optional-intent checks.

| Registry activation | `api` | `managed` | `self_hosted` | `hybrid` | unresolved |
| --- | --- | --- | --- | --- | --- |
| `always` (model provider, model, context policy) | needed | needed | needed | needed | needed |
| `non_api` (hosting platform) | not needed | needed | needed | needed | depends on mode |
| `self_hosted` (accelerator, compute profile, inference engine) | not needed | not needed | needed | depends on mode | depends on mode |
| `optional` (storage) | optional | optional | optional | optional | optional |

`hybrid` local-serving kinds stay **depends on mode**
(`HYBRID_SERVING_PATH_UNDECIDED`). Frozen v1 limits them to local-serving paths,
and #112 explicitly introduces no hybrid policy, so this slice never decides
which hybrid paths serve locally.

The mode is resolved exactly as current-draft invalidation already resolves it:
one enabled `primary` `deployment_mode` whose pinned catalog item carries
`spec.mode`. A missing, disabled, ambiguous or unrecognized mode stays `null`
and is never guessed.

## API

- `DeploymentModeRequirementGuidance.of(components, mode)` returns
  `DeploymentModeRequirements`: one `KindRequirementGuidance` per T1/T2 kind with
  its tier, frozen cardinality, `ModeRequirement`, stable `ModeRequirementReason`
  key, `SlotStatus` and the saved enabled and disabled selection IDs.
- `DraftCurrentInputs.deploymentModeRequirements(source)` resolves the mode from
  the same pinned catalog as current-draft evaluation.
- `DeploymentModeRequirementGuidance.transition(before, after)` lists
  `newlyUnmet`, `resolved`, `newlyAwaitingMode`, `newlyRetainedNotNeeded` and
  `requirementChanged` kinds, so a committed action can carry a visible change
  description. A kind that only moved into `AWAITING_MODE` (the mode was disabled,
  or `self_hosted` switched to `hybrid`) is listed in `newlyAwaitingMode`, never in
  `resolved`: it is undecided, not satisfied or no longer needed.

Presence status:

- `SATISFIED`: an enabled `primary` selection exists (the role frozen rules
  dereference).
- `MISSING`: needed, with no enabled selection. Disabled selections stay listed.
- `PRIMARY_MISSING`: needed, with enabled selections in other roles only. A
  secondary is never promoted.
- `RETAINED_NOT_NEEDED`: not needed in this mode, but saved work is kept exactly
  as entered, including settings and links.
- `AWAITING_MODE`: applicability is not decided here; saved work is kept. It
  covers two cases, so presentation must branch on `reason`: `MODE_UNRESOLVED`
  waits for a mode decision, while `HYBRID_SERVING_PATH_UNDECIDED` has a resolved
  `hybrid` mode and waits for a serving-path decision.
- `NOT_SELECTED` and `SELECTED_WITHOUT_PRIMARY` for kinds with nothing saved or
  optional kinds without a primary.

## Boundaries

- Guidance is not compatibility. Frozen rules such as
  `rule.selfhost.requires.infrastructure` and the current-draft evaluation stay
  the only compatibility authority; "satisfied" asserts nothing about validity.
- Computation is pure. It reads saved selections and never adds, removes,
  disables, re-enables, promotes, re-roles or reconfigures a selection, or
  repairs a link. A mode switch is still one existing `Replace` command and one
  saved revision; this slice only recomputes guidance around it.
- An unknown registry `activation` value is a frozen-contract change and fails
  closed instead of being guessed.
- The registry `tier` and `cardinality` are frozen data. Cardinality-one kinds
  keep their existing active-duplicate rejection in `DraftSelections`.

## Evidence

`DeploymentModeRequirementsTest` covers every mode and the unresolved state,
presence statuses, cardinality, API to self-hosted to API and managed to hybrid
switches through managed `Replace` commands and saved revisions (one revision per
action, all other selections and settings byte-identical), disabling the mode,
primary removal with a retained secondary, link cleanup and input immutability.
These are synthetic JVM results only. Native presentation, installed-device and
receiving review for #112 remain separate.
