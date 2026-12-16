# Paged catalog search ordering

This is a bounded contribution to
[Android #82](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/82)
criteria 1 and 4: request ordering, stale-response rejection, page retry and
deduplication for a catalog search that loads more than one page. The canonical
acceptance record remains `docs/delivery/android/work-packages/07.01.md` in
`Pick-Your-AI/pickyour.ai`. No work-package checkbox, owner or acceptance path
changes here.

## What it adds

`CatalogPagedSearch` in `core/src/main/kotlin/ai/pickyour/core/catalog/` is a
thread-safe, in-memory state holder with no transport, in the same style as
`AnalysisCoordinator`. An adapter asks it for an opaque ticket, calls a page
source with that ticket's request and continuation token, classifies any failure
and reports the result back. The holder decides what the list may show:

- **Keyed searches:** `CatalogSearchRequest` holds the snapshot digest, query
  text, tier and kind facets and sort. Every change starts a new search with its
  own pages. Facets must name the frozen registry's tiers and kinds; a kind that
  is not in the selected tier is rejected rather than shown as an empty result.
- **Distinct states:** first-page loading, first-page failure, an empty result,
  and loaded results with the next page none, available, loading or failed. A
  failed next page keeps the earlier rows visible.
- **Ordering:** only the newest ticket can change state. A late page for an old
  query, facet, sort or snapshot, a superseded retry, a cancelled attempt or a
  repeated callback returns false and changes nothing. Each search has at most
  one page in flight, so pages append in request order.
- **Retry without duplicates:** a failed page is retried explicitly with a fresh
  ticket for the same continuation. Rows already shown (same ID and version) are
  dropped when a source repeats them.
- **Fail closed:** a page with more than 100 rows, a repeated row within one page,
  or a row outside the frozen registry or the requested facets is an invalid
  response. A repeated continuation token, or more than three pages in a row that
  add no new rows while still offering a continuation, stops loading with an
  invalid-response failure rather than an end of results, because later rows may
  be missing. A configurable total (default 1,000 rows) stops loading with a
  distinct limit state. None of these three stops can be retried: both failure
  states carry `retryable = false`, so a screen can offer a new search instead of
  Retry without calling `retry()`. Rows already shown stay visible, and a new
  search starts over.
- **Snapshot change:** the first search after the snapshot digest changes is
  marked `snapshotChanged`, so the screen can tell the user the catalog differs
  from the list they saw.
- **Diagnostics:** requests, tokens, states and tickets do not print the query
  or continuation values.

`SyntheticCatalogPageSource` pages over the existing bundled preview snapshot
through `PreviewCatalogBrowser`. Its tokens are local page numbers with a
`synthetic-page:` prefix, it refuses another snapshot's request or a token it did
not issue, and it is for development and tests only. It is not the adopted
catalog API.

## Evidence

`CatalogPagedSearchTest` runs against a 25-row, three-page fixture whose rows
share one display label and carry no detail specs, and against the bundled
29-kind fixture. It covers all canonical kinds through the paged path, an empty
query result, query/facet/sort combinations, pages of an old query returned in
reverse order after a newer query, an intermediate page timeout with a retry
that overlaps earlier rows, first-page failure and cancellation, a snapshot
change, malformed and looping pages, a run of pages with no new rows, the
result limit on the first and later pages, the `retryable` flag on each kind of
failure, redacted diagnostics and fifty
concurrent superseded completions. These are JVM tests only.

## Not done here

- No network transport, API version, wire fields or remote paging contract. Those
  follow the adopted API contract and the review route in
  [research #40](https://github.com/Pick-Your-AI/pick-your-ai-research/issues/40).
- The preview Activity still uses its existing local browser; wiring this holder
  into the screen, cancelling the transport on supersession and restoring loaded
  pages after process recreation are follow-ups.
- No real catalog publication, accepted display labels, installed-device,
  accessibility or receiving-role evidence.
