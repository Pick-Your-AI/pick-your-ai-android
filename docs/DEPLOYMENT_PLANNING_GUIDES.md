# Deployment planning reference guides

This native view supplies API, managed, self-hosted and hybrid reference guidance
inside the existing core T6 planning section. A user explicitly opens a guide to
read external prerequisites, monitoring considerations and remaining limits.
Only one guide is expanded at a time. Opening a guide does not classify the
saved build, choose a catalog item, change optional activation, or run a check.

This is a bounded continuation of
[Android #52](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/52).
The separately reviewed operational selection editor and its receiving PR #504
remain a distinct source and execution checkpoint. This guide does not extend
that receiver's frozen scope.

## Reference edition and source authority

The UI identifies **Android planning guide 1**, interpreted against the existing
frozen **configuration contract 1.0.0**. It does not describe a new contract
version. Its reference text is checked against these exact accepted Research
files at commit 17924a4143ac6ca7db0725a04f5f41c4ce1f35ac:

| Source | Exact Git blob | Sections consumed |
| --- | --- | --- |
| [Deployment](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/17924a4143ac6ca7db0725a04f5f41c4ce1f35ac/research/T6-deployment-operations/deployment.md) | 08c3dacf4ce574071a4ce88a13509be42ace5f38 | Mode definitions; deployment steps S1–S51 with their applicability and source limits; checklist per mode; single-host runtime and rollback limits; retention and human-review readiness reconciliation |
| [Monitoring](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/17924a4143ac6ca7db0725a04f5f41c4ce1f35ac/research/T6-deployment-operations/monitoring.md) | c56f0ca430629a01620d3988933e4b1c5891e910 | Signal sources by mode and the following coverage/unknown limits |

These are source-bound reference interpretations. They do not accept every
Research hypothesis, qualify a live provider offering, or adopt a successor
schema, rule, telemetry contract or readiness verdict. Research #37 keeps
deployment mechanics, #36 keeps measured quality and promotion gates, and #38
keeps actual signals, thresholds, routing and telemetry-failure behavior.

| Reference | Meaning and external preparation | Monitoring and limits retained |
| --- | --- | --- |
| API | Provider-operated shared serving. Identify the exact offering, model/version, region, access and effective data controls. Shared serving can still require model-access setup, a deployment object, invocation identity and readback. | Bind client observations and eligible provider signals to their actual scope. Provider-internal capacity or queues may be unavailable. Billing delay and recorded budget preferences do not establish an enforced spend stop. |
| managed | Provider-operated dedicated or reserved serving. Qualify the actual endpoint, version, capacity, access, rollout and recovery path. Reservation steps require an actual reservation. | Keep client and exposed endpoint/platform signals distinct. Neither the provider label nor the mode supplies internal hardware evidence, a universal rollback capability or a universal cost. |
| self-hosted | User-operated serving. Identify the actual CPU/device, host-memory and storage arrangement, image/weights/runtime pins, access boundaries, startup behavior and measured workload. | Qualify supported engine, host and client observations. An exporter, health endpoint or catalog capacity fact is insufficient evidence. Single-host and clustered recovery need their own mechanics and compatible retained artifacts. |
| hybrid reference | Compose the applicable plans for the actual serving components and the connections between them. Multiple API providers alone do not establish hybrid serving. | Preserve each component's requirements, known failures, unknowns, signal scope, data boundaries and cost coverage. A whole-build label cannot suppress an applicable local check. |

The fourth reference is not a fourth frozen mode or a saved configuration
field. The existing deployment-mode selection still refers to its exact catalog
identity and version; this view receives neither. No mode is selected by
default or inferred from a provider name, a legacy sample selection or a
partially completed draft.

Applicable data controls must be reviewed before the first protected upload,
storage or request, including effective retention, content capture and sink
region. A privacy review is not deferred until traffic cutover. The reference
keeps unknown evidence unknown and known unsupported required operations
negative. It supplies no default thresholds, secret values, execution commands
or assurance that effective settings have been read back.

## Native behavior and authority boundaries

DeploymentPlanningGuides is a dedicated Kotlin/Views component. The existing
T6PlanningSection contains it through one additive construction call. The
guide receives an Activity, a lifecycle predicate and an explicit navigation
callback that cancels pending catalog viewport restoration. It receives no
draft, catalog data, profile, report, storage adapter, worker or execution callback.

The accepted viewport continuation adds one lazy callback at the Activity's
T6 construction site. Only an explicit live reference click consumes pending
catalog restoration, including an accessibility click without a touch/key
event. Restoring the reference's display state does not invoke that callback.
The callback is lazy because the catalog is initialized later in onCreate;
no early read of its uninitialized field occurs. The entire accepted viewport
implementation remains unchanged.

The existing T6 source caption and five selection summaries remain authoritative
for their existing scope. Pending edits refer to the acknowledged saved
revision. Loading and unreconciled recovery continue to withhold counts, even
if another disk read could find a newer head. Reference navigation remains
available in those states and does not replace the unavailable result.

Each card uses native buttons and text. The button labels distinguish reading
and hiding a reference; the selected state and accessible headings describe the
expanded card. Controls have minimum 48 dp dimensions, paragraphs wrap, and
the existing page scroll container makes individual text lines reachable.
There are no nested scrolling regions, web views, link spans, generated
commands, clipboard actions, intents, download actions or background tasks.

The view has one stable resource ID. Its own saved state is a Bundle containing
only the parent view state, reference-state format 1, and an optional fixed
reference key. Child text is excluded from hierarchy-state dispatch. Unknown
keys or future formats restore a collapsed reference. This is display state;
it carries no private draft inputs, selected catalog identity, consent or save
token. Normal Activity recreation separately restores existing draft controls
under their original authority checks.

An action requires the guide to remain attached, its Activity to be live, and
the lifecycle predicate to permit it. Detached and destroyed controls cannot
change the retired view. No dialog, asynchronous completion or external
operation is introduced.

## Declared native regression coverage

DeploymentPlanningGuidesActivityTest declares ten native interaction cases:

1. Open all four references before the first save and with every optional tier
   disabled, preserving the disk, existing source caption and saved revision.
2. Preserve exact deployment/monitoring selections, private title/objective/
   context and opaque credential-reference fixtures, catalog browsing context,
   optional choices and retained history while navigating all references.
3. Keep pending editor inputs and acknowledged selection summaries unchanged.
4. Open a reference while a queued draft read withholds every selection count;
   retain the selected reference when the actual read completes.
5. Parcel-round-trip the display state and recreate the Activity while keeping
   pending inputs separate; retired controls cannot affect the new view.
6. Preserve unavailable planning after a newer external disk write, even when
   the reference display state is restored.
7. Reject unknown reference keys and future display-state formats by restoring
   collapsed, without changing any saved selection.
8. Reject detached controls while allowing the reattached current view to
   navigate normally, with unchanged storage.
9. Direct and accessibility reference clicks cancel a delayed exact-catalog
   restoration while preserving its search, filters and page, using real native
   planning/catalog views in a secondary Activity.
10. At 320 dp, right-to-left layout and double font scale, reach every button and
   every line of the expanded reference text with no ellipsis or ancestor
   clipping.

The workflow requires the exact ten methods in their actual JUnit class and
rejects missing or duplicate methods, a wrong suite, report-total mismatches,
failures, errors and skips. Existing guards remain unchanged.

At this authoring checkpoint these are source-level tests, not a claimed native
execution. A completed original report must be tied to its exact executed
source before receiving acceptance. The local shared filesystem was full;
no original test failure or pass is inferred from the decision not to start a
new Gradle process. Installed-process, physical-device, TalkBack and release
evidence remain separate.

## Issue #52 acceptance remains scoped

The literal criteria are preserved:

| Criterion | Contribution and remaining acceptance |
| --- | --- |
| Core planning summary preserves readiness, limitations and relevant deployment/monitoring guidance. Detailed configuration exports and operational catalog breadth follow scope decisions; actual runtime provisioning remains separate. | Adds manually selected source-bound reference guidance and preserves existing acknowledged/unavailable summaries. Exact current-source execution and the broader readiness/receiving decisions remain necessary. No export or provisioning is enabled. |
| Every supported core planning summary identifies remaining deployment prerequisites and relevant monitoring limitations without claiming execution. | The four reference views expose relevant external steps and limits. They do not compute selected-build applicability or establish that every required build-specific prerequisite has been identified. |
| Any enabled detailed export reproduces the supported configuration and omits secrets; unsupported operations are labelled rather than emitted as working commands. | Detailed export remains disabled in this scope. The private-input navigation controls do not substitute for an export-redaction test. |

The first implementation subtask, “Define the core planning summary's deployment
prerequisites, monitoring considerations and unresolved operational decisions
for each supported mode,” receives the reference mapping above. The third,
“Implement planning output that identifies required external steps, source
versions, credentials to obtain separately and actions requiring later
authorization,” receives an explicit reference edition and these view
boundaries. Neither is a claim of complete selected-build applicability.

The second subtask, “Map detailed deployment/monitoring selections and export
fields only where accepted contracts and reviewed evidence support them,”
retains its own operational-selection and conditional-export scope. The fourth,
“Validate export redaction and retain readiness findings, cost coverage and
limitations when a plan is saved or shared,” remains open. No export is
introduced by this guide.

The existing website receiving-record path
docs/delivery/android/work-packages/13.05.md in
Pick-Your-AI/pickyour.ai remains the intended acceptance location pending its
explicit placement decision. This repository note does not relocate that
record, appoint a reviewer or close #52.


## Applying the existing readiness and approval checklist

Core T6 planning stays visible when T3–T5 are disabled. The guest-local slice
covers bounded API and self-hosted planning, descriptive managed comparison and
side-by-side hybrid alternatives. Detailed managed assessment and integrated
hybrid analysis remain conditional. [Android #24 scope record](delivery/android/work-packages/01.02.md)

Use the Research step and readiness IDs to review the selected serving components,
including the connections in a hybrid plan. Record the acknowledged draft revision,
the exact offering or runtime and the relevant source and configuration versions.
For each applicable row, identify the external prerequisite, who supplies its
evidence and what is still missing. Record a reason for every inapplicable row.
Keep unresolved applicability, missing measurement and known unsupported
operations visible. [T6 per-mode checklist](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/17924a4143ac6ca7db0725a04f5f41c4ce1f35ac/research/T6-deployment-operations/deployment.md#checklist-per-mode), [T6 readiness checks](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/17924a4143ac6ca7db0725a04f5f41c4ce1f35ac/research/T6-deployment-operations/deployment.md#readiness-checks-by-source-component)

Record which monitoring signals are available for each component and where
coverage is missing, including alert delivery and failure of the monitoring
pipeline. Review access, content capture, retention and destination before the
first protected use. Name the external credentials needed and the responsible
role. The authorized operator obtains credentials separately. Keep credential
values out of the plan and its evidence. The current draft summary withholds
price coverage and resource estimates. Preserve that limitation when reviewing
a saved plan.
[T6 monitoring privacy requirements](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/17924a4143ac6ca7db0725a04f5f41c4ce1f35ac/research/T6-deployment-operations/monitoring.md#privacy-requirements-for-logs), [current draft summary](CURRENT_DRAFT_SUMMARY.md#current-results-and-core-planning)

For a later operational go/no-go, Research check R22 calls for the applicable
evaluation results and a signed decision. Keep a sanitized reference with the
operational evidence. An entered `approval_ticket` is a planning reference.
Provisioning, monitoring activation, spending and release require their
applicable execution authority.

Detailed export remains conditional under J5. If enabled later, validate the
accepted version and field projection with synthetic private notes and
credential-like inputs. Verify that the supported configuration, findings, cost
coverage and limitations retain their source revision across save, reopen and
share. Check omission of secrets, visible unsupported operations, preservation
of the acknowledged draft after cancellation or rejection, and absence of
execution side effects. The existing private snapshot and guide-navigation
fixtures cover their own paths. Record the core and any enabled export results
with their exact source versions and T3–T6 research and Android receiving review
in the canonical 13.05 record.

### Planning report completeness

Record the target environment and confirm that the applicable scope supports it.
Link each applicable checklist row to evidence for that environment and the
recorded source revision. When evidence is unavailable, state what remains
unknown. Leave the report incomplete while the environment is missing or
unsupported, a row has unresolved applicability, an inapplicable row lacks a
reason, an applicable row lacks a matching evidence link, or an unknown remains
unresolved. A named unknown tells the reviewer what evidence to obtain.


## Original hosted navigation-fixture observation

The first guide source-stage execution in #519 used actual prepared commit
`5327e80710ae88779aef1c9edd84e987e1897ecd`, tree
`623806b453bf89586c2dfe9bde69a4f7e90c72aa`. Native test compilation succeeded.
All 377 methods ran: the 367 prior methods and nine new guide methods passed,
while the new delayed-viewport method failed in its first, direct-action branch
at an expected scroll position of 111 versus an observed 2478. The accessibility
subcase had not yet been reached. The complete original native ZIP was hash/CRC
verified, and all 33 XML identities plus the exact failure are recorded; this
failure is not a guide pass or an installed-device result.

That fixture measured its expected position before dispatching the first
complete drawing and queued window/focus work. The guide action calls the
existing cancellation synchronously; the pending-anchor callback itself checks
that live pending identity before any scroll. The test-only correction now
settles layout, pre-draw and main-looper work while catalog readiness is still
withheld. It proves the exact old anchor is present before the guide action and
absent immediately afterwards through the public saved viewport state, then
records the settled reference position before enabling catalog selection.

Both direct and accessibility action paths, the final unchanged-scroll
assertion, the distinct old-anchor destination, filter/page state, real saved
identity and disk bytes remain required. No production, resource or workflow
byte changes in this correction. Its actual new execution must be qualified
separately; the original 377-method/one-failure observation remains retained.


### Focus-separated causal navigation fixture

The first correction also remained red: source `9b137afe`, actual prepared
`b98863a0`/tree `0a97a121`, run `39203297813` and native job
`117900657150` executed all 377 native methods with one failure. The original
XML again identifies the direct branch, expected scroll 111 and actual 2328,
at line 430. All ten method identities were present; nine guide methods passed.
The new before/after saved-state checks passed, so the actual old anchor was
present before the reference action and absent afterward, before read-ready.
This does not turn the final failed scroll assertion into a pass, nor prove that
a catalog restoration callback caused the remaining movement. The accessibility
branch of that failed method was still not reached.

The next test-only correction explicitly gives the chosen guide button focus
and settles that navigation before recording its position. Android's pinned
[API-28 ScrollView implementation](https://android.googlesource.com/platform/frameworks/base/+/android-9.0.0_r3/core/java/android/widget/ScrollView.java)
can reveal a descendant when focus changes, separately from the catalog's
pre-draw restoration. The artificial leading gap and a programmatic click do
not themselves establish a focused guide. This is a source-based explanation
of a confound to isolate, not an observed original focus trace.

For both direct and accessibility actions, the fixture now verifies the actual
guide focus before and after catalog readiness, separately checks that enabling
the controls does not move that focused viewport, and retains the original
final unchanged-scroll assertion after pre-draw. Each action also has a causal
negative control with the same real catalog, view hierarchy and guide: only the
test-supplied navigation cancellation is omitted. That branch must preserve the
exact pending hash/row/offset and actually restore the old, distinct destination.
The successful branch must consume the old anchor before readiness and preserve
the selected reference position. Both branches retain the filter/page, exact
saved-baseline/disk and no-outgoing-Intent checks. No production, resource,
workflow, test-method identity or authority boundary changes in this correction;
actual corrected execution and review remain separate gates.


### Actual View focus observation

The focus-separated source also retained its failure: actual prepared
`4bab7689`/tree `4c59e2d6`, native job `117905440209`, executed
377 methods with one failure at the new line-419 focus observation. The chosen
button's `requestFocus()` returned true, while `owner.currentFocus` returned null.
That assertion occurs before the reference action and causal positive/negative
branches, so none of their outcomes is claimed from this failed method. The
other nine guide methods passed; the earlier two original failures remain
separate.

Inspection of the exact pinned Robolectric 4.17 `shadows-framework` JAR
(SHA-256 `ee580073a51a045e3950280c16e7d07382cd47f9049053a01f7a6d1dcc6a0527`,
verified against committed dependency metadata) shows that
`ShadowActivity.getCurrentFocus()` returns only its separate `currentFocus`
field; `setCurrentFocus()` directly assigns that field. This test therefore
must observe the actual View hierarchy rather than populate a shadow value.

The narrow correction checks the chosen button's actual `isFocused` state
and uses `scroll.findFocus()` for all three focused-child observations. It
does not set `ShadowActivity.currentFocus`. The real readiness, unchanged-scroll,
old-anchor negative-control, storage/filter and direct/accessibility assertions
remain unchanged. No production or configured guard changes, new execution
claim or reinterpretation of the original failures is made.

## Receiving the accepted editor autosave

The signed guide source from #548 is composed with accepted main
`4da017adcc4112acfa1d254529b41b06fd98ccc0`, which includes #439's canonical
editor autosave. The Activity join is the ordinary merge output. The sole
workflow conflict is resolved by retaining the entire accepted workflow and
the exact original 30-line guide attendance block; removing that block restores
the complete accepted workflow. The guide implementation, resources, ten test
method identities and all prior attendance checks remain unchanged.

The former guide tests were authored before editor autosave was available. Their
pending-input and unchanged-disk assertions now explicitly cover the period
before the accepted 750 ms delay. The suite uses the existing `AutosaveUiClock`
to deliver requested traversal frames without advancing a millisecond deadline.
It neither replaces the actual scheduler nor disables production autosave.
The original navigation, private-field, saved-history, delayed-viewport,
recreation and unavailable-authority assertions are retained.

The pending-input case also exercises the real boundary: navigate through all
four references, advance to one millisecond before the existing deadline, open
another reference and verify that the acknowledged head and disk are unchanged.
After the final millisecond, the actual canonical worker must acknowledge
exactly one new revision containing the pending input, with the prior selected
components, optional intent and workload retained. The selected reference stays
open, and another complete delay creates no duplicate revision. This observes
that reference navigation neither cancels nor restarts editor autosave.

The parcel-recovery case explicitly checks its unchanged-disk observation before
the deadline. The newer-head recovery case additionally advances beyond two
delays and requires the same unavailable planning, retained pending text,
disabled save action and exact external head. A reference still supplies no
authority to overwrite or acknowledge an unreconciled draft.

These are source-level expectations until actual execution of this new
composition is qualified. The original #519 failures and successes, #548's
actual `1c17663d` execution, and the accepted autosave results retain their exact
source identities. No failure or success of this new union is inferred from
those earlier runs, and no installed-device or deployment acceptance is added.
