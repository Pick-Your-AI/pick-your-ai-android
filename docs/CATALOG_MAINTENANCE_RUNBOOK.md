# Android catalog maintenance runbook

This runbook records the paper procedure for ongoing catalog maintenance: permitted
rechecks, source-conflict correction, rights changes, stale prices and known-issue
communication, with the audit trail left to its owners. Reproduce the historical searches
in a local checkout of commit c9b87f94651cd79854bf2ea5f6972effcd68a301 using the scopes
below. The file:line citations use the line numbers in the checkout containing this
runbook. Source rights, retrieval methods and freshness values remain owner decisions.

The work this runbook supports is tracked as the Android catalog-maintenance work item
(Pick-Your-AI/pick-your-ai-android#55). Its native prerequisite is
Pick-Your-AI/pick-your-ai-android#39, which owns the approved freshness rules,
retractions, supersession and change notification; this runbook consumes that output and
does not build it.

## 1. Maintenance register and permitted rechecks

The maintenance register is a paper record. It lists each production source, whether the
source is pinned or current, the permitted retrieval method, and the receiving evidence
owner. At this commit no source is approved for integration: docs/SOURCE_USE_REGISTER.md:6
records that every source retains Not approved for integration, and
docs/SOURCE_USE_REGISTER.md:9 records that checking the register itself never approves a
source. The register therefore carries each source as Not approved, and the permitted
recheck method for every source is provisional until an owner grants source rights.

A permitted recheck is a scheduled, paper-described re-examination of a source whose rights
are approved. Until such an approval exists, the procedure is: record the source as Not
approved, record the pinned-versus-current fact class, record the receiving evidence owner,
and stop. No recheck is run, because no retrieval is authorized: automated retrieval must
follow approved per-source rights, and no unauthorized scraping, new commercial agreement or
data purchase is implied by maintenance planning.

Facts are classified as pinned or current. The fact-class distinction exists in code at
core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:17, where
FactClass carries VERSION_PINNED and CURRENT_STATE. A pinned fact does not expire; a
current fact carries a capture date or none. The register records this class per source so
a stale current claim is never mistaken for a pinned one.

## 2. Freshness

Freshness is a presentation policy, not a maintenance workflow, at this commit. The
freshness model is core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:46,
a sealed interface EvidenceFreshness with three cases: VersionPinned (a pin that does not
expire), AsOf (a value captured at an instant), and DateUnavailable
(EvidencePresentationPolicy.kt:50, a current value with no capture date).

The resolution is core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:84-88:
a VERSION_PINNED claim presents VersionPinned; a CURRENT_STATE claim (EvidencePresentationPolicy.kt:86)
presents AsOf when a capture date exists, and DateUnavailable when it does not. A current
claim with no capture date therefore presents DateUnavailable and never a dated or
version-pinned answer.

A recorded cost whose freshness is not established says so: at
core/src/main/kotlin/ai/pickyour/core/pricing/CostEstimateAdapter.kt:62 the inspected
estimate sets freshness to CostEvidence.NOT_ESTABLISHED. A maintenance procedure that
receives such a record must carry the not-established state forward; it must not invent a
capture date or upgrade the record to current.

## 3. Supersession

Supersession is discard-and-replace semantics at this commit, not a published-artifact
supersession record. A pinned hash stays readable after newer bytes are activated:
core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt:62 records that
ordinary install never evicts and that pinned hashes remain readable after activation of
newer bytes, and VerifiedArtifactCache.kt:103 records that ordinary install or pinned reads
never reclaim old pins. A reopened build that references an affected historical artifact
can therefore still read the pinned bytes; the history is preserved.

The exact-pin reader resolves only the supplied byte digest and opaque item ID/version and
caps a single read at
MAX_BYTES = 1_048_576 (core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt:88);
a read never substitutes an active pointer or a latest-version match
(PreviewCatalogPinResolver.kt:27), and a pin whose exact version is absent reports
EXACT_VERSION_MISSING rather than falling back to a newer version
(PreviewCatalogPinResolver.kt:80). Cache cleanup is bounded: at most
CURRENT_CLEANUP_ENTRIES = 256 entries are processed per bounded scan
(core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt:287). That bounded scan
belongs to the opt-in private current-value storage and reclaims only its inactive hashes;
ordinary install and pinned reads never reclaim old pins
(VerifiedArtifactCache.kt:103), so a stale pinned artifact is preserved, not reclaimed in
bounded steps.

When a newer value supersedes an older one, the older callbacks are discarded but their
possible durable effects are not erased: core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt:106
records that superseding or closing discards callbacks, not their possible durable effects.
A supersession procedure must not rewrite the historical evidence; it marks the newer value
current and leaves the pinned record intact.

A published-artifact supersession record (a durable statement that artifact X is superseded
by artifact Y, across cached clients and shares) does not exist at this commit. It is part
of prerequisite #39's output and is consumed, not built, here.

## 4. Retraction

Retraction handling is measured absent at the historical baseline. Search run: grep -rniE "retract"
over core/, preview/, docs/ with .kt/.java/.md includes and --exclude-dir=.git, excluding
CATALOG_MAINTENANCE_RUNBOOK.md, returned three matches, none an implementation: docs/ANDROID_PREVIEW.md:227 and
docs/EVIDENCE_POLICY.md:50 both describe prerequisite #39's intended output (approved
freshness rules, retractions, supersession and change notification), and
docs/API_CONSUMER_INTAKE.md:96 is a resource/evidence binding row that mentions retraction
in passing. No code path retracts a published catalog claim.

The retraction procedure is therefore a placeholder that cites #39: when a source right is
revoked or a claim is corrected, the retraction rule, the supersession record and the change
notification come from #39. This runbook names the input and waits; it does not define the
retraction mechanism.

## 5. Stale prices and stale reports

A stale report is an explicit state, not a silent one. At
core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt:95 the last successful
report is kept and is explicitly stale while it is not the current result
(PreviewDraftAnalysis.kt:96 holds the stale report as a nullable value). A reader is told
the report is stale; it is never presented as current.

The cache does not let a stale guard outlive its waiters: at
core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt:278 removal happens
after the channel closes and no waiting caller retains a stale guard.

The stale-price procedure follows the quarantine-and-correction path the issue asks for:
the issue directs a simulation of a stale price, a changed runtime fact and a withdrawn
display right, followed by the corresponding quarantine/correction path. When a price is
stale, the record is marked stale, the stale state is
surfaced, and the correction path is followed. Because no retrieval is authorized and no
source is approved, the actual re-verification waits on #39 (freshness and retraction rules)
and on a service (live retrieval). The paper procedure records the quarantine and correction
steps; it does not run them.

## 6. Audit

The catalog-change audit trail is measured absent at the historical baseline. Search run: grep -rniE
"audit" with .kt/.java/.md/.py/.toml includes and --exclude-dir=.git over core/, preview/,
docs/, scripts/, tests/, contracts/, excluding CATALOG_MAINTENANCE_RUNBOOK.md,
check_catalog_maintenance.py and test_check_catalog_maintenance.py, returned 89
matching lines in 33 files, none a
catalog-maintenance audit trail. The matches fall into three unrelated groups: guardrail
enforcement modes, engineering and security audits (for example
docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md:43, which records operational audit
metadata for a service, and docs/SECURITY_RESPONSE.md:64, which assesses prior use through
available audit records), and issue or proposal inventories. No code or doc records a
catalog-change audit trail for this runbook.

The audit trail is therefore deferred to its owners: the service owner records it under the
execution authority the issue names (runtime execution, outreach, paid resources and public
release each require their applicable execution authority, and issue creation alone does not
perform them), or the repository records a paper audit
trail that does not exist today. This runbook states the absence and names the search; it
does not propose the trail as decided.

## 7. Owner questions

These are decisions for the repository owner. Each lists at least two options and the
file:line that grounds it. None is recommended or decided here.

Q1. Which sources are approved for maintenance retrieval, and at what freshness? Options:
(a) keep every source Not approved for integration as recorded in
docs/SOURCE_USE_REGISTER.md:6 and deliver only the paper procedure; (b) approve a named
source for a permitted recheck method, which requires a rights decision the repository does
not hold. file:line: docs/SOURCE_USE_REGISTER.md:3-9.

Q2. What is the approved freshness rule for current-state facts, and who sets it? Options:
(a) adopt the existing FactClass.CURRENT_STATE and AsOf presentation
(core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:17 and
:84-88) as the freshness model; (b) define a separate freshness rule owned by prerequisite
#39. file:line:
core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:46-51 and
:84-88.

Q3. How is a corrected or revoked claim traced without rewriting historical evidence?
Options: (a) rely on the pinned-hash retention already present
(core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt:62 and :103) plus the
stale-report state (core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt:95-96);
(b) add a supersession or retraction record, which is prerequisite #39's output. file:line:
core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt:62 and :103;
core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt:95-96.

Q4. Who owns the catalog-change audit trail, and where is it recorded? Options: (a) the
service owner records it under the execution authority the issue names (runtime execution and
outreach require their applicable execution authority, and issue creation alone does not
perform them);
(b) the repository records a paper audit trail, which is measured absent at the historical
baseline. file:line: docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md:43;
docs/SECURITY_RESPONSE.md:64.

Record home: the receiving record for this work package lives in the website repository and
is already asked for in the open incident-runbook review (Pick-Your-AI/pick-your-ai-android#92);
it is not decided here and this runbook does not depend on it.

## 8. What this runbook does NOT do

- It performs no retrieval: no scraping, no network fetch, no new source, no price lookup.
  Automated retrieval must follow approved per-source rights, and no unauthorized scraping,
  new commercial agreement or data purchase is implied by maintenance planning; no source
  is approved for integration (docs/SOURCE_USE_REGISTER.md:6).
- It does not build, redesign or pre-empt prerequisite #39. The approved freshness rules,
  retractions, supersession and change notification are #39's output
  (docs/EVIDENCE_POLICY.md:50); this runbook cites and consumes them.
- It does not change the frozen contract package. The imported contracts/v1 package is
  frozen (modules.toml:39 records frozen = true for contract_package.v1) and its consumer
  baseline is docs/CONTRACT_ADOPTION.md:3; new fields, semantics or endpoints require the
  agreed versioning and affected-owner review through the research repository.
- It proposes no production code. Code location is unresolved (the work item leaves the
  exact code location unresolved until the repository/module decision), so the
  deliverable is this paper procedure plus a checker. If code were ever proposed for the
  core module, it would stay within that module's registered line caps and would not touch
  the frozen package.
- It decides no owner question. Q1-Q4 above are recorded with options and grounding, not
  resolved.
- It runs no recheck, publishes no change explanation, and performs no live lookup. Those
  need a service and their applicable execution authority (runtime execution and outreach
  require their applicable execution authority, and issue creation alone does not perform them).
