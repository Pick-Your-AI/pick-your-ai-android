# Release cadence

## Purpose

This document records when the platform policy record is refreshed and what evidence
must be retained when it is. It extends the published refresh triggers to contract
changes and SDK end-of-support notices.

It is a record, not a decision. It grants no release, store or production authority.

## The published retention rule

Quoted from docs/PLAY_POLICY_REGISTER.md:81-83, not paraphrased:

"Retain the access date, applicable clause, exact artifact/source and actual review or
execution receipt. All #54 acceptance criteria remain open until the canonical receiving
record and current ledger accept the complete evidence."

## The refresh triggers

Triggers 1 to 9 are published at docs/PLAY_POLICY_REGISTER.md:78-80. Triggers 10 and 11
extend that set to contract changes and SDK end-of-support notices. Trigger 12 refines
trigger 2, because a lockfile or wrapper change is a dependency change. Each carries
its own source.

| # | Trigger | Source | Owner role | Retained evidence |
| --- | --- | --- | --- | --- |
| 1 | Target API change | docs/PLAY_POLICY_REGISTER.md:79 | release qualification owner | access date, clause, artifact, receipt |
| 2 | Dependency change | docs/PLAY_POLICY_REGISTER.md:79 | repository maintainer | access date, clause, artifact, receipt |
| 3 | Permission change | docs/PLAY_POLICY_REGISTER.md:79 | repository maintainer | access date, clause, artifact, receipt |
| 4 | External destination change | docs/PLAY_POLICY_REGISTER.md:80 | repository maintainer | access date, clause, artifact, receipt |
| 5 | Enabled feature change | docs/PLAY_POLICY_REGISTER.md:80 | repository maintainer | access date, clause, artifact, receipt |
| 6 | Audience change | docs/PLAY_POLICY_REGISTER.md:80 | support/operations owner | access date, clause, artifact, receipt |
| 7 | Publisher change | docs/PLAY_POLICY_REGISTER.md:80 | support/operations owner | access date, clause, artifact, receipt |
| 8 | Track change | docs/PLAY_POLICY_REGISTER.md:80 | support/operations owner | access date, clause, artifact, receipt |
| 9 | Regions change | docs/PLAY_POLICY_REGISTER.md:80 | support/operations owner | access date, clause, artifact, receipt |
| 10 | Contract version change | docs/REPOSITORY_SCOPE.md:163 | contract lane owner | access date, clause, artifact, receipt |
| 11 | SDK deprecation or end-of-support notice | docs/PLAY_POLICY_REGISTER.md:34-38 | release qualification owner | access date, clause, artifact, receipt |
| 12 | Lockfile or wrapper change (refines 2) | core/gradle.lockfile, gradle/wrapper/gradle-wrapper.properties:4 | repository maintainer | access date, clause, artifact, receipt |

## When the refresh happens

The official pages are refreshed at the next implementation assessment, immediately
before submission, and whenever any trigger above occurs.
Source: docs/PLAY_POLICY_REGISTER.md:78-80.

## Bounds on this cadence

- A refresh records a fact. It does not approve a release, a store listing or production
  use.
- The acceptance criteria stay open until the canonical receiving record and the current
  ledger accept the complete evidence. Source: docs/PLAY_POLICY_REGISTER.md:82-83.
- The recorded pins describe this experiment. They are not Play compliance and not a
  qualified device matrix. Source: docs/REPOSITORY_SCOPE.md:10-11.
- Supported product devices and fresh platform and store requirements remain separate
  release qualification work. Source: docs/proposals/02-native-architecture.md:173-175.

## What this document is not

- It is not a release approval and not a store submission record.
- It is not a change proposal. It does not ask for a value to be raised or lowered.
- It does not replace the canonical policy register, the acceptance record or the ledger.
- It does not claim any run, device result, store result or production verification that
  was not performed.

## Candidate review and retention

At each applicable trigger, record the proposed candidate and compare it with the last
verified configuration in the [compatibility register](COMPATIBILITY_REGISTER.md), if
one exists. Otherwise record that no verified baseline is available. Follow the
[dependency maintenance checklist](DEPENDENCY_MAINTENANCE_CHECKLIST.md) for dependency
changes. Reproduce the exact candidate, review upstream provenance and
compatibility, and run applicable conformance, migration and installed-release checks
against the named matrix. Record commands, revisions, results, failures and untested
cells. The partial cross-version fixture work in PR #881 does not itself establish
migration or cross-client acceptance. A missing prerequisite or receipt remains a gap;
never promote a proposal on the strength of a synthetic example.

Before an affected release, recheck official platform and store requirements and retain
the source, access date and applicable clause. Record the decision and approved
product/support communication route for deprecation, including affected clients and
saved records. Preserve old artifact, source, mapping and incident references so a
reported defect can be reproduced or its evidence gap identified. Review is triggered
by events above; this document sets no new calendar, CI gate or release policy.
