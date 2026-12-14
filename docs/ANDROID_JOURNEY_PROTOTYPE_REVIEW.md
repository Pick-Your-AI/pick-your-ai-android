# Android journey prototype review map

Supporting source walk-through for [Android #29](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/29).
This walkthrough uses Android main commit
[`c9b87f94651cd79854bf2ea5f6972effcd68a301`](https://github.com/Pick-Your-AI/pick-your-ai-android/tree/c9b87f94651cd79854bf2ea5f6972effcd68a301).
Use that checkout to resolve the relative source and test links. The original
source review examined
[`4696b00a2520c93a4cbfb530d20058c572bab30a`](https://github.com/Pick-Your-AI/pick-your-ai-android/tree/4696b00a2520c93a4cbfb530d20058c572bab30a).

This map connects existing controls, record identities and unavailable branches
into one review protocol. It adds no prototype implementation or acceptance
decision. Source and test inspection were performed; no new build, test run,
installed-app traversal, participant session or Android usability result is
recorded here. Existing guides retain their own historical execution receipts.
The canonical #29 acceptance record remains
`docs/delivery/android/work-packages/06.01.md` in `Pick-Your-AI/pickyour.ai`.
This supporting document neither relocates nor duplicates that record or its
validators. Android UX/accessibility receiving review remains required there.

## Selected journeys and review boundary

Consume the [accepted product decision](proposals/01-product-scope.md), especially
J1–J5, E4 and A1–A5, and the [repository scope](REPOSITORY_SCOPE.md).
J1 Start, J2 Discover/assemble, J3 Review tradeoffs and J4 Return are the guest-local
slice. J5 Exchange/revisit remains conditional later. The phone configures a
planned system; it is not automatically its inference target.

The earlier product document supplies a design desk review, while
[ANDROID_PREVIEW.md](ANDROID_PREVIEW.md) and individual feature guides supply
bounded controls and receipts. The map below joins their current entry points
without treating an earlier receipt as execution of this integrated protocol.
Use the [acceptance baseline](ACCEPTANCE_BASELINE.md) for the actual window,
device, assistive-input and qualification requirements; the compact/expanded
review below does not replace that matrix.

| Literal #29 criterion, preserved | Supporting material here | Evidence still needed for acceptance |
| --- | --- | --- |
| Original PCPartPicker-inspired component rows, selection flow, persistent summary, comparison and evidence drilldown; validate actual Android usability. | Current surface map and J1–J4 control sequence | Actual Android task observations, original-branding/copy/assets review and receiving disposition |
| Each primary journey has a reviewable end-to-end prototype including failure/unknown states. | Current reachable branches, failure-state matrix and explicit J5 unavailable disposition | Executed integrated prototype review on the required layouts; accepted disposition of unavailable capabilities |
| Users can reach status/price reasons without losing build context; branding/copy/assets are original. | Separate current-rule, recorded-price and context-return paths | Observed navigation/comprehension findings and independent Android UX/accessibility review |

E4 treats PCPartPicker component comparison, explanations and versioned revisit
as transfer hypotheses, not observed Android behavior. This review requires no
copy of external screens or assets. The pinned
[preview icon](../preview/src/main/res/drawable/ic_preview.xml) uses the
palette-aligned `#263441` background. Review this vector, the repository's
[text resources](../preview/src/main/res/values/strings.xml) and relevant
feature resources for originality and rights. Record the review separately.

## Current surface map

These are sections and owned dialogs in one scrollable
[PreviewActivity](../preview/src/main/kotlin/ai/pickyour/android/preview/PreviewActivity.kt),
not an implemented multi-screen navigation graph. The summary appears before the
editor in that content. It is not a fixed overlay: test returning to it after
deep inspection instead of assuming it remains on screen. Dialog navigation must
preserve the captured draft/catalog/revision context and reject retired controls.

| Product surface | Current entry and return | State owner / source |
| --- | --- | --- |
| Start / local library | **Create local draft**, **Manage local drafts**, **Duplicate saved draft**; explicit confirmation owns switching | Activity `confirmCreate`, `showLibrary`, `loadDraft`; [local library guide](ANDROID_PREVIEW.md#bounded-local-draft-library) |
| Workload / part list | Labelled title, objective/context and workload inputs; saved component list; component editor / Configure actions | [WorkloadSection](../preview/src/main/kotlin/ai/pickyour/android/preview/WorkloadSection.kt), [SelectionEditSection](../preview/src/main/kotlin/ai/pickyour/android/preview/SelectionEditSection.kt), [workload guide](WORKLOAD_EDITOR.md) |
| Catalog | Search, tier/kind/sort choices, local page controls, exact result row | [CatalogBrowseSection](../preview/src/main/kotlin/ai/pickyour/android/preview/CatalogBrowseSection.kt); [browse and row boundaries](CATALOG_ROW_AUTHORITY.md) |
| Component detail / evidence | Result opens detail; **Review all recorded details**, **Review all recorded prices**, **Review sources**; Close returns to underlying context | Activity `showDetails`; [complete detail guide](CATALOG_DETAIL_BROWSER.md), [price context](CATALOG_PRICE_CONTEXT.md), [source policy](NAVIGATION_BOUNDARY.md#android-source-navigation-adapter) |
| Selection / Add | **Use in draft** → **Add new selection** → editable role/settings/enabled form → **Commit local revision**; cancellation keeps the draft | SelectionEditSection `fromCatalog`, `addForm`; Activity `commitSelection`; [selection handoff](COMPONENT_SELECTION_HANDOFF.md) |
| Selection / Replace | **Use in draft** → displayed exact-target **Replace** action → confirmation → **Commit local revision**; no editable role/settings form | SelectionEditSection `fromCatalog`, `confirm`; [PreviewSelectionForms.replace](../core/src/main/kotlin/ai/pickyour/core/preview/PreviewSelectionForm.kt) preserves local identity, role, enabled state, settings and links through the managed replacement command |
| Summary / current status | Saved/pending/loading/unavailable summary, recorded-component expansion and existing destination actions; **Inspect current rule observations** → finding → **Inspect affected selections** | [CurrentDraftSummarySection](../preview/src/main/kotlin/ai/pickyour/android/preview/CurrentDraftSummarySection.kt), [CurrentDraftCheckSection](../preview/src/main/kotlin/ai/pickyour/android/preview/CurrentDraftCheckSection.kt); [summary](CURRENT_DRAFT_SUMMARY.md), [current checks](CURRENT_DRAFT_REEVALUATION.md) |
| Component comparison | Detail **Add to comparison** → **Compare selected components**; remove pins or close | [CatalogComparisonSection](../preview/src/main/kotlin/ai/pickyour/android/preview/CatalogComparisonSection.kt); [comparison guide](CATALOG_COMPARISON.md) |
| Saved-draft / revision comparison | **Compare saved local drafts** chooses both draft/revision pairs; **Compare two retained revisions** stays within acknowledged history | Activity `showLibraryComparison`, `showComparisonPicker`; [LibraryRevisionComparison](../preview/src/main/kotlin/ai/pickyour/android/preview/LibraryRevisionComparison.kt), [library comparison guide](LOCAL_LIBRARY_COMPARISON.md) |
| Recorded cost / retained snapshots | **Inspect synthetic cost fixture** → **Review all recorded cost fields**; separate **Inspect saved snapshots** reads an existing retained archive | [CostInspectionSection](../preview/src/main/kotlin/ai/pickyour/android/preview/CostInspectionSection.kt), [SnapshotEvaluationSection](../preview/src/main/kotlin/ai/pickyour/android/preview/SnapshotEvaluationSection.kt) |
| Exchange / import | No initial document import/export/public shared-build journey; unsupported external entries have a bounded recovery path | [entry boundary](NAVIGATION_BOUNDARY.md#incoming-entry-and-local-recovery-76-partial), [component-route distinction](COMPONENT_SELECTION_HANDOFF.md#bounded-component-route), J5 disposition above |

The comparison surfaces have different meanings. Catalog comparison retains exact
item/version/snapshot pins and is transient read-only UI. Local comparison uses
captured saved editing inputs, with both local IDs and revisions visible. Neither
is a combined cost, current evaluation or recommendation. Retained snapshot
inspection is another explicit read of an existing archive, not an import action
or automatic projection of the editor.

## J1–J4 synthetic walk-through

The following is a reproducible review sequence, not a completed session. Use a
disposable synthetic local dataset and the accepted product document's public-text
scenario. Select identities actually present in the loaded bundled catalog; keep
the exact item version and snapshot hash. Do not replace missing fixtures with
invented production entries, rates, evidence or measurements. Record actual IDs
and revisions when execution occurs; none are assigned by this protocol.

1. **J1 — start and acknowledge.** Launch normally, wait for storage resolution,
   then explicitly create a disposable local draft. Enter public synthetic
   workload text and leave some required inputs unanswered. Compare the summary's
   unanswered status with the raw fields. **Save locally** uses the same guarded
   save path as ordinary autosave; wait for the actual acknowledgement before
   treating the revision as saved. Repeat with one invalid field, correct it and
   verify that no rejection becomes zero or a saved valid prefix. Observe rather
   than assume whether autosave has already acknowledged a valid edit.
2. **J2 — discover.** Use search, kind/tier filters and paging to open an actual
   fictional component. Read its ID/version/catalog context and complete recorded
   fields; return and verify the same browse state and local draft identity.
   Use a filter with no matching rows, then recover through current controls.
   The opaque **Select sample** action is separate from structured selection;
   it cannot stand in for the next step's typed component transaction.
3. **J2 — configure.** From a fresh detail on the exact acknowledged draft,
   choose **Use in draft**. For **Add new selection**, complete the editable
   role/settings/enabled form for the exact selected catalog kind/item/version.
   After Add is acknowledged, return to the same item to expose a **Replace**
   target of that kind. Inspect its exact-target confirmation. That branch has
   no editable role/settings fields. For each branch, cancel once and verify
   unchanged saved content, then reopen a fresh action and choose
   **Commit local revision**. Wait for acknowledgement and review the summary.
   Add should advance the revision. The bundled catalog has one item/version per kind.
   Replacing the newly added item with its same pin should keep the acknowledged
   revision, selection identity, role, enabled state, settings and links.
   Record a changed-version replacement as unexecuted on the bundled catalog.
   The existing `searchReplacementPreservesPrimaryAndSecondaryIdentitiesAndExactlyTheirRoles`
   test [S2] uses a newer synthetic version in a second snapshot and checks
   retention on a new revision. A pending main-form edit disables selection from
   detail until a fresh action can capture the acknowledged record. Inspection
   must preserve that edit.
4. **J3 — evaluate and inspect reasons.** On the acknowledged draft, observe
   rechecking/current/withheld/unavailable status. When a current observation is
   available, open its finding and read the outcome, severity, recorded reason
   and recorded remediation. Check that unknown, skipped and reported failure
   stay distinct. For an unknown finding, read the general outcome explanation
   and any separate producer-observed phase. **Applicability**
   means evaluation stopped before the assertion because rule applicability
   was undetermined. **Assertion** means the rule applied and its assertion
   yielded an undetermined result. Expect the general explanation even when
   the captured finding supplies no phase. The
   [completed Current result](../core/src/main/kotlin/ai/pickyour/core/evaluation/DraftCurrentEvaluation.kt)
   accepts the recorded evaluation step from the
   [private evaluator pass](../core/src/main/kotlin/ai/pickyour/core/evaluation/FrozenDiagnosticEvaluator.kt)
   for the same Current request and exact findings list. The evaluator records
   the step during that single pass. A work-limit or unsupported-operation
   rejection withholds the result and any partial phase.
   Phase describes the evaluation step. Cause, a feasible next action, and
   measured capacity or quality require separate evidence. Then follow
   **Inspect affected selections** and its version/context details and return
   through the owned Back actions. Record whether the displayed binding and
   affected selections stay understandable. Edit a main field and confirm that
   the old result loses current authority before the next acknowledgement.
5. **J3 — estimate boundary and price reasons.** In current summary, price
   coverage and resource estimates remain unavailable. The reachable cost detour
   is **Inspect synthetic cost fixture** and **Review all recorded cost fields**.
   Read its own bound build/revision/pricebook, currency, period, declared coverage,
   covered/unpriced/unclassified selections, exact amounts and assumptions.
   Catalog **Review all recorded prices** separately exposes the selected item's
   recorded price context. Close either inspection and verify the original editor
   and saved revision. No step computes a current-draft quote or transfers those
   amounts into it; this is a visible capability gap in the integrated journey.
6. **J3 — compare catalog entries.** Add two admitted exact catalog pins of
   different kinds through their details, open **Compare selected components**,
   and toggle differences. Use the bundled `cat.compute_profile.fixture` and
   `cat.storage.fixture` entries. Check repeated headings, non-comparable fields
   and each item's separate price conditions. The bundled catalog can exercise that
   comparison boundary. Record a same-kind alternative comparison as unexecuted
   with those inputs. Return to the same editor. A third distinct pin requires
   removal first; this engineering bound is not an accepted product comparison
   limit. Core T6 planning remains reachable through the summary's existing
   planning action regardless of optional T3–T5 disposition.
7. **J4 — save, return and compare history.** Save a valid edit, such as
   `12.3400` in **Monthly budget amount**, and wait for acknowledgement.
   Record the saved draft ID, revision and value. In a separate edit, replace
   the whole budget field with `invalid amount`. Confirm the invalid-input
   indication and that **Save locally** is disabled. Open **Reopen saved copy**
   and choose **Keep edits**. Verify the raw invalid value stays visible and
   the acknowledged revision stays the same. Open **Reopen saved copy** again
   and choose **Reopen** to discard the disposable edit. After the read
   completes, verify the saved value, draft ID and revision. Use **Manage local
   drafts** to reopen the chosen local identity. With two available disposable
   saved drafts, use **Compare saved local drafts**, select each before/after
   revision explicitly, and inspect a complete changed value. Use **Compare
   two retained revisions** for the single-history alternative. Equal revision
   counters are not equal draft identities. Closing comparison must not switch,
   restore or write either side.
8. **J5 — unavailable branch.** Verify that no document-import, export or public
   shared-build control promises the conditional journey. A private preview
   component route can inspect an exact component after an explicit action;
   it is not a shared build or document import. A rejected cold external entry
   must not acquire the previous draft; explicit library/new-draft recovery has
   its own confirmation. Do not enable services, send a link or import real data
   to manufacture completion of this branch.

## Failure and unknown-state review

Use the existing synthetic tests and their fixture constructors for failure
preparation. An installed replay needs an authorized disposable build/dataset;
do not corrupt a real user's store or change packaged production inputs. The
table specifies what to inspect, not newly observed outcomes. “Blocked” here is a
UI admission state, not a claim that the Project work item has an evidenced blocker.

| State / branch | Required review question and recovery | Existing source/test anchor, inspected only |
| --- | --- | --- |
| Loading | Are old counts/results withheld during storage read and catalog reload? Can a late response revive a retired inspection? Wait/retry using fresh controls. | Summary `aDelayedReadWithholdsCountsAndOldActionsUntilActualCompletion` [S1]; current checks `catalogReloadRevokesBeforeIoAndSameBytesReturnWithANewAttempt` [S4] |
| Empty / incomplete | Are a confirmed empty component list, unsaved/unavailable counts, unmatched catalog search and unanswered workload visibly different? Can the reviewer reach the original input? | Summary `emptyDraftHasASummaryWithExplicitCurrentResultLimits`, `requiredInputsNavigateInOrderAndInvalidInputTargetsTheExistingError` [S1]; browse [S3] |
| Offline / missing pin | Bundled local reads need no service. Is unavailable exact historical data explicit rather than replaced with latest? No network-sync, remote search or full-system offline guarantee follows. | [Exact pin recovery](CATALOG_PIN_RECOVERY.md), [pin-recovery tests](../preview/src/test/kotlin/ai/pickyour/android/preview/CatalogPinRecoveryActivityTest.kt), Activity `loadCatalog` |
| Error / conflict | Does failed/corrupt/unsupported/busy storage preserve pending text and prior acknowledged content with explicit recovery? Can failed cost inspection retry without old amounts? | [Draft-load recovery tests](../preview/src/test/kotlin/ai/pickyour/android/preview/DraftLoadRecoveryActivityTest.kt); `realSaveConflictWithholdsUntilTheCanonicalReopenRecovers` [S4]; cost rejection/retry [S6] |
| Invalid pending edit | Does **Keep edits** retain the invalid raw input and saved revision? Does confirmed **Reopen** restore the acknowledged value and revision? | `canceledReopenCannotDiscardPendingFields`, `workloadInputsRetainExactValuesAndInvalidPendingTextAcrossRecreation` [S3] |
| Blocked admission | Are selection controls disabled on pending/unconfirmed input? Does unsupported cold entry require explicit local recovery? Does a retired action remain inert after recreation? | `pendingBuilderTextDisablesSearchSelectionAndRemainsUntouched` [S2]; [IncomingEntryTest](../preview/src/test/kotlin/ai/pickyour/android/preview/IncomingEntryTest.kt); [legacy Back behavior](LEGACY_BACK_NAVIGATION.md) |
| Incompatible / unknown / skipped | Can the reviewer distinguish outcome from severity and reported incompatibility from incomplete evidence without losing the bound finding? Can they recognize an unknown phase when it appears? | [Outcome tests](../preview/src/test/kotlin/ai/pickyour/android/preview/CurrentDraftFindingOutcomeActivityTest.kt), [current outcome and phase](CURRENT_FINDING_OUTCOMES.md#producer-observed-unknown-phase), [provisional guidance](PROVISIONAL_FINDING_GUIDANCE.md), context [S5] |
| Partial / unknown price | Are a recorded partial subtotal, unknown coverage, unpriced selection, missing pricebook and zero distinct? Can all assumptions and full decimal values be reached? Current draft cost stays unavailable. | `declaredCoverageZeroAmountsOldTimesAndProducerClaimsNeverBecomeBudgetOrFreeApproval` [S6]; [cost presentation](COST_PRESENTATION.md), [catalog price context](CATALOG_PRICE_CONTEXT.md) |
| Unavailable comparison / history | Do absent exact pins and unavailable/deleting/unsupported local entries keep identity and recovery rather than substitute another version/draft? | [Catalog comparison](CATALOG_COMPARISON.md); `failedAndUnavailableLibraryReadsKeepExplicitRecoveryWithoutChoosingAnotherDraft` [S7]. [Fixture setup](../preview/src/test/kotlin/ai/pickyour/android/preview/LibraryRevisionComparisonActivityTest.kt#L93-L108) serializes load and acknowledged save on the Activity worker. |
| Context after sibling navigation | Can the reviewer close a detail, cost or comparison view and still identify the same editor and saved revision? Retired sibling controls must not replace the current view or write. | `comparisonRetiresDetailSelectionBeforeItCanChangePendingFields` [S8]; `recreationPreservesPendingEditorDataAndDiskButRetiresAllInspectionWindowsAndControls` [S6]; context [S5] |

## Phone and expanded-layout qualification, unexecuted

Replay the sequence and failure branches in the environments selected by
[ACCEPTANCE_BASELINE.md](ACCEPTANCE_BASELINE.md), including compact and expanded
windows, rotation/live resizing and the required keyboard, font-scale, RTL and
assistive-input cases. Record exact source/build artifact, dataset hashes,
draft/revision/result identities, API/OS/image or physical-device fingerprint,
window dimensions, font scale, locale/layout direction and input/assistive mode.
Keep emulator, physical-device and manual accessibility observations separate.

For each step record the actual controls used, expected identity/state, observed
identity/state, navigation or comprehension failure, screenshot/log reference and
recovery outcome. Mark an unattempted branch **unexecuted**; mark a failed task
failed, with its recovery observation. A source-discovered limitation can be
recorded before execution, but cannot become a participant finding or task pass.
Record no task-time, success rate, satisfaction or causal user claim without an
actual session and its permitted evidence.

Review whether all primary actions remain reachable with complete labels,
whether dialog Back returns to the intended reason/context, whether the summary
can be found after scrolling, and whether current versus recorded/fixture amounts
and results are understood. Check keyboard focus and TalkBack traversal separately
from visual layout. Existing [checked-choice semantics](CHOICE_ACCESSIBILITY.md),
[catalog presentation](CATALOG_BROWSE_PRESENTATION.md), simulated target/layout
assertions and the [native workflow](../.github/workflows/core.yml) are useful
starting evidence. The workflow's
[Require producer-bound Current unknown-phase regressions](../.github/workflows/core.yml#L206-L235)
step checks the exact eight named, passing Core cases in the JUnit report.
Workflow source describes the check. Installed completion requires its own
observations.

No new native/manual result or navigation/comprehension finding is supplied by
this document. Remaining gaps include the integrated installed J1–J4 review,
actual Android usability, original-branding review, qualified real data/source
rights, current cost/resource producers, J5 activation prerequisites, and exact
Android UX/accessibility receiving acceptance. External participant sessions
retain the issue's approved consent/outreach boundary. Preserve all live #29
subtasks, criteria and failure cases in its canonical receiving record before any
completion decision; this partial source map closes none of them.

[S1]: ../preview/src/test/kotlin/ai/pickyour/android/preview/CurrentDraftSummaryActivityTest.kt
[S2]: ../preview/src/test/kotlin/ai/pickyour/android/preview/CatalogSelectionHandoffActivityTest.kt
[S3]: ../preview/src/test/kotlin/ai/pickyour/android/preview/PreviewActivityTest.kt
[S4]: ../preview/src/test/kotlin/ai/pickyour/android/preview/CurrentDraftCheckActivityTest.kt
[S5]: ../preview/src/test/kotlin/ai/pickyour/android/preview/CurrentDraftFindingContextActivityTest.kt
[S6]: ../preview/src/test/kotlin/ai/pickyour/android/preview/CostInspectionActivityTest.kt
[S7]: ../preview/src/test/kotlin/ai/pickyour/android/preview/LibraryRevisionComparisonActivityTest.kt#L366
[S8]: ../preview/src/test/kotlin/ai/pickyour/android/preview/CatalogComparisonAuthorityActivityTest.kt
