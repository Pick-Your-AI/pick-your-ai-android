# Android #73 evidence audit worksheet

This local worksheet prepares the receiving audit for Android #73 against
source `c9b87f94651cd79854bf2ea5f6972effcd68a301`. Its example is fictional.
Customer validation is **unvalidated**.
The canonical receiving record is
`Pick-Your-AI/pickyour.ai:docs/delivery/android/work-packages/15.08.md`.
[Android #73](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/73)

## Source and protocol inputs

Use #47’s reviewed record for the qualification requirements, review roles
and G1–G4 evidence gates. Use the product scope for the A1–A5 hypotheses and
J1–J5 journeys, and the acceptance baseline for their expected and failure/recovery
states. J1–J4 are the core journeys. J5 is conditional and stays in its
inactive-state scope until the prerequisites for activation are accepted.
[#47 receiving record](delivery/android/work-packages/01.06.md),
[product scope](proposals/01-product-scope.md),
[acceptance baseline](ACCEPTANCE_BASELINE.md),
[guest-local diagnostic scope](ANDROID_PREVIEW.md)

The November #73 receipt records a reviewed, two-file draft against Android main
`e1d36c4a411ca0d0001fe2cdeb738fcccb14a790`. Its patch is
`campaign/android73-validation-protocol-final.patch`, with SHA-256
`f5aca9df3267c668c24feacf34d19b4c7fa28bef45341f9e762e764b52990c5e`
and expected staged tree `0dde8e44eef6f9cae810be9321fb314b87080f2e`.
The historical base is available locally. The patch and reviewed tree are
missing from the inspected local sources. If the patch becomes available,
verify its digest, apply it only in a fresh worktree at the historical base,
check that it adds exactly two files and 273 lines and preserves all eight
relative links, and verify its staged tree and `git diff --cached --check`.
[November #73 receipt](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/73#issuecomment-6985195735)

Research #63 owns the canonical instrument and operational approvals. The
November receipt cites its qualified approval as drafted. Before fieldwork, the
product/user-research receiver must confirm the actual controller, contact and
how participants can exercise their rights, as well as the platform, access,
interviewer, final wording, recipients and channels. The receiver also approves
the Android adaptation and the plan for participant contact, consent, retention
and anonymized reporting. Reference the approval privately and record the
protocol revision, task-to-hypothesis mapping and decision criteria before
collection. Obtain informed consent for each authorized session.
[Research #63](https://github.com/Pick-Your-AI/pick-your-ai-research/issues/63),
[qualified approval as drafted](https://github.com/Pick-Your-AI/pick-your-ai-research/issues/63#issuecomment-6564695884)

## Criterion audit

Use the criterion ledger for the literal text. Label the evidence for each
proposed finding as a fictional example, internal walkthrough or authorized
participant session. Fictional and walkthrough entries retain that scope even
when every field is filled in. A session-based customer validation claim
requires evidence from an authorized participant session.

Trace each user-validation claim to the criterion, the decision rule fixed
before results, the approved protocol, the consent reference for that session
and the sanitized task evidence for the exact version. A missing link leaves
the affected claim unvalidated. Record the gap and route it to the responsible
reviewer.
[Criterion ledger](delivery/criterion-evidence.json)

| Criterion | Evidence for the receiving decision | Current disposition |
| --- | --- | --- |
| 73.1 | Operational approval for the exact Android protocol, consent for the authorized session, sanitized task observations and the receiver’s criterion decisions | Fieldwork and receiving decisions pending |
| 73.2 | Evidence type, approved protocol revision, authorized task evidence, participant and measurement limitations, and the exact version studied | Customer evidence unvalidated |
| 73.3 | Decision rule fixed before results, assessed results and limitations, and a receiving decision that records unperformed customer research as unvalidated | Release acceptance pending |

For each future observation, record the journey and hypothesis, expected
behavior and pre-agreed rule, exact app source commit/tree and artifact
hash/variant, dataset and contract pins, approved non-identifying environment
details, actual task outcomes, failure/recovery evidence, and assisted steps or
measurement limits. Keep task outcomes and observed limitations separate from
participant interpretations.

Use only approved anonymized summaries and non-identifying evidence references
in acceptance artifacts. Participant names, contact details, account and device
identifiers, consent forms, raw notes and captures, and combinations of details
that could identify a participant belong in approved research storage if #63
authorizes their collection. Keep the evidence lookup there under the approved
access and retention rules.

Record the receiver’s actual accept, narrow or reject decision, its rationale,
scope and review reference. A complete evidence trace remains pending until
the required receiver records a decision. Route unresolved findings to the
responsible feature or research role.

| Claim | What the trace must support |
| --- | --- |
| Usability | How a person completed, misunderstood or recovered from a specific task under the recorded conditions |
| Decision correctness | Whether the conclusion follows from the versioned rules, source evidence and recorded constraints |
| Customer demand | A separately approved research measure of whether the problem and product are wanted |
| Willingness to pay | A separately approved research measure of willingness to pay under stated conditions |

## Fictional paper example

`EXAMPLE-J3` has evidence type **fictional example**. It illustrates the
distinction between a task outcome and an interpretation. The baseline expects
missing cost coverage to stay visible.
In the example, a made-up summary displays a storage subtotal and labels the
compute meter unpriced. The fictional interpretation is “compute is free.”
Record the displayed state and the interpretation in separate fields. Route
that mismatch as a possible J3 comprehension problem and require a separate
reference check for any claim about a decision’s correctness. Its app artifact,
protocol and participant receipt fields are empty, so the audit records
**customer validation unvalidated** and **receiving decision pending**. Demand
and willingness to pay each remain unvalidated.

## Receiving handoff

Android quality and the affected feature owners review the eventual exact
artifact, limitations and criterion-by-criterion decisions for the canonical
record. Android #119 carries forward #73’s unvalidated status until that evidence
is received. [Android #119](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/119)

Any source publication uses a verified signature, the actual required checks,
independent review and the coordinated Android merge lane.
[Contributor workflow](../CONTRIBUTING.md), [CI baseline](CI_BASELINE.md)
