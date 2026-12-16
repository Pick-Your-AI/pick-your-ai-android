# Offline observability handoff drill

This tabletop exercise supplements [the observability design](OBSERVABILITY_DESIGN.md).
It uses fictional values only. It does not configure a collector, call a service,
send a diagnostic, validate retention, or demonstrate operational readiness.
Do not substitute real reports, identifiers, URLs, credentials, or user content.

## Setup

On paper or in an isolated scratch file, define two releases:

| Release | App | Service API | Catalog |
| --- | --- | --- | --- |
| A | `fixture-app-a` | `fixture-api-a` | `fixture-catalog-a` |
| B | `fixture-app-b` | `fixture-api-b` | `fixture-catalog-b` |

Use an in-memory receiver map keyed by fictional occurrence ID, initially empty.
A receipt contains only the fixed category `api`, stage `read`, outcome
`unavailable`, and the three fictional version values. The Android OS API level
is not the service API version. The receiver map is a teaching aid, not an
approved schema or a production deduplication policy.

## Walkthrough

1. Project occurrence `a` for release A into a receipt. Add a fictional canary
   field to the input and check that it is absent from the projected receipt.
   Record a fictional receiver receipt separately from a fictional responder
   acknowledgment and action.
2. Replay occurrence `a` with identical fields: the map retains one entry.
   Submit occurrence `b` with the same release: it is a distinct entry. Submit
   `a` with release B: flag a conflict; do not overwrite the original.
3. Clear the map. Simulate an unavailable destination: no entry is stored and
   no acknowledgment is claimed. An explicit later simulated retry may store
   one entry; this exercise does not authorize automatic retry.
4. Omit the service API version, then substitute an unrecognized fictional
   value. In each case mark that identity unknown and withhold the simulated
   version-bound handoff. Do not substitute the Android OS API level or a
   version from another occurrence.
5. Simulate disabled and unavailable collection independently. Neither produces
   a receipt, and neither is evidence of health. Simulate a receiver receipt
   with a missing, rejected, or mismatched acknowledgment: none establishes a
   responder action.

## Record the result

Record the date, design revision, each step's pass or failure, and any correction
needed, using fictional values only. A completed tabletop is local design evidence.
Actual delivery, approved data controls, retention, operating ownership, response
and the O1–O6 gates remain separate prerequisites described in the design. Keep
[Android #44](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/44)
open until its full acceptance and receiving review are complete.
