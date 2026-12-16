# On-device snapshot disclosure

A bounded partial contribution to
[Android #104](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/104)
(offline catalog and drafts), for its subtask "Show snapshot identity, as-of/freshness
and cached coverage, distinguishing missing cached content from an empty real
catalog". The canonical acceptance path remains
`docs/delivery/android/work-packages/12.02.md` in `Pick-Your-AI/pickyour.ai`. This
change does not close #104, change its prerequisites (#22, #82) or establish
installed-device, rights, freshness or receiving acceptance.

## What the browse section now discloses

`PreviewCatalogBrowser.read` keeps the snapshot's recorded `id`, exact `revision`
and literal `captured_at` as `PreviewCatalogSnapshotIdentity`. Rows constructed
directly, without `read`, carry no identity. `PreviewCatalogBrowser.coverage`
splits every frozen canonical kind, in registry order, by whether this exact
snapshot records at least one entry for it.

`CatalogBrowseSection` appends one text view after its existing controls, so the
positions of the facets, status, results and paging buttons are unchanged. The
per-kind note is the one exception: it joins the existing announced status. It shows:

| Catalog state | Disclosure |
| --- | --- |
| No validated snapshot loaded, or the catalog became unavailable | Contents and coverage are unknown. It is never shown as an empty catalog or as zero items. |
| Snapshot read from bytes | Snapshot ID, exact revision and recorded `captured_at`, stated as snapshot metadata and not a freshness check or current-availability claim, and that browsing reads this local copy without a network connection. |
| Rows without recorded identity | The snapshot version and capture date are unknown. |
| Any loaded snapshot | Item count and how many of the canonical kinds it covers. |
| Some kinds have no entry | How many kinds are missing from this local copy, stated as missing local coverage rather than evidence that none exist. |
| Kind filter on a missing kind | A per-kind note with the same meaning, added to the polite live-region browse status right after the empty-result message, so screen readers announce it with that result (WCAG 2.2 SC 4.1.3). |

Recorded values stay literal and are isolated with the existing bidi formatter.
Counts use quantity resources in the resource locale. No snapshot hash is shown
here; the existing detail views keep their own identity display.

## Limits

The current catalog still comes from the bundled synthetic fixture, which covers
all canonical kinds, so the missing-kind lines appear only for partial snapshots
such as those in tests. This change adds no network transport, refresh, retention
policy, source-use right, pricebook substitution, freshness threshold or
server-only operation. Reconnect reconciliation, pending server-only evaluations
and the remaining #104 criteria are outstanding.

## Verification

- Core: four cases in `PreviewCatalogBrowserTest` cover the recorded identity and
  complete coverage of the bundled fixture, a partially covered snapshot, a large
  revision and literal timestamp, and manually constructed rows.
- Preview: `CatalogLocalSnapshotActivityTest` covers the unloaded and unavailable
  states, a partial snapshot with a missing-kind filter, rows without identity, and
  the real `PreviewActivity` after the bundled catalog loads. These are simulated
  Robolectric results, not device or network evidence.
