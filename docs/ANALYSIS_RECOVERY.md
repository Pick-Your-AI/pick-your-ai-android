# Typed analysis recovery (partial #81)

Part of [#81](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/81)
(Android 06.05, system and error states). This slice covers analysis states
only. Draft-load recovery is separate: the existing `DraftLoadRecoveryText`
guidance and the open draft-path tests are not changed here.

`core/src/main/kotlin/ai/pickyour/core/analysis/AnalysisRecovery.kt` maps every
`AnalysisCoordinator` snapshot to a reason, the actions a screen may offer, and
what is missing when repeating cannot help. It adds no new failure class and
does not change `AnalysisFailure` or the coordinator.

| State or failure | Reason | Actions | Missing requirement |
| --- | --- | --- | --- |
| No bound draft | `NO_DRAFT` | Go back | Draft |
| Inputs bound, not started | `NOT_STARTED` | Retry | |
| Pending | `LOADING` | Cancel, go back | |
| Cancelled | `CANCELLED` | Retry, go back | |
| `OFFLINE` | `OFFLINE` | Retry, go back | |
| `TIMED_OUT` | `TIMED_OUT` | Retry, go back | |
| `STORAGE_UNAVAILABLE` | `STORAGE_UNAVAILABLE` | Retry, go back | |
| `SERVICE_UNAVAILABLE` | `SERVER_FAILURE` | Retry, go back | |
| `UNAUTHORIZED` | `PERMISSION_DENIED` | Go back | Access |
| `NOT_FOUND` | `UNAVAILABLE_VERSION` | Go back | Published version |
| `INVALID_INPUT` | `INVALID_INPUT` | Edit input, go back | Valid input |
| Succeeded | none | none | none |

Rules the tests pin:

- Every non-success state has a usable action, and a state without Retry names
  what is missing. Pending always offers Cancel, so no state is a spinner with
  no way out.
- Retry repeats the exact attempted identity with a fresh ticket. It never moves
  to newer catalog, graph, ruleset or price pins, and a failure never shows an
  older or current report in place of the missing one.
- `retryFrom` and `cancelFrom` act only while the shown snapshot is still the
  coordinator's state, under the coordinator's own lock. A double tap, a stale
  screen, changed inputs or concurrent taps start at most one request, and a
  stale Cancel cannot stop a newer attempt.
- Retry reads only. Recovery never writes, clears or replaces the draft, so
  entered values stay as they are.
- There is no sign-in flow in the client, so permission denied explains the
  missing access instead of offering one.

Not in this slice: the Activity screens and string resources that present these
recoveries, offline transition observation, sync conflicts (no write path yet),
the remaining #81 matrix, and the 06.05 UX and accessibility receiving review.
Evidence is JVM only: no emulator, device or live service.
