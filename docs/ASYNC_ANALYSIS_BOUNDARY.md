# Asynchronous analysis boundary

This is a partial delivery for [Android #58](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/58)
(data and domain boundaries). It adds the SDK-independent dispatch, cancellation and typed
failure boundary in `:core`, plus catalog, Build and evaluation-report adapters that reuse the
existing strict frozen-v1 decoders. It does not wire the preview Activity or any screen, add a
remote transport, or change frozen v1.

## Pieces

| File (`core/src/main/kotlin/ai/pickyour/core/analysis/`) | Responsibility |
| --- | --- |
| `AnalysisCoordinator.kt` (existing) | Opaque tickets; only the current attempt may change state. |
| `AnalysisDispatcher.kt` | Runs an `AnalysisSource` on a worker executor, returns results through a delivery executor, propagates cancellation to superseded attempts and ends with the owner's lifetime (`close`). |
| `AnalysisFailureBoundary.kt` | The one typed failure boundary. Every adapter exception becomes one `AnalysisFailure`; throwable text, causes and backend messages are dropped. |
| `AnalysisCancellation.kt` | Cooperative cancellation handed to each attempt so a transport or stream can abort. |
| `FrozenDocumentSources.kt` | Interchangeable catalog, Build and report adapters. Preview, local and remote variants differ only in the stream opener and `AdapterKind`. |

## Rules the dispatcher enforces

- `request`, `cancel` and `close` run on the delivery context (the UI thread in the app). Calls
  from another thread fail fast.
- `AnalysisSource.load` runs only on the worker. If the worker executor would run it on the
  delivery context, the dispatcher throws before any IO.
- A result changes state only while its ticket is current. A newer request, a cancel, or `close`
  makes every older result invisible, even when the adapter ignores its cancellation.
- A newer request signals the older attempt's `AnalysisCancellation`. Its `onCancel` hooks run
  on the delivery context, so they must be quick and non-blocking.
- The observer only sees accepted transitions, only on the delivery context, outside the
  dispatcher's lock, and never after `close`.
- A rejected or inline worker, a stray adapter cancellation, an unexpected exception, an adapter
  `Error` (rethrown on the worker afterwards) or a throwing observer ends in a typed `Failed`
  state or a scheduled attempt rather than leaving `Pending` forever. There are no automatic retries: a retry
  is a new request with a fresh ticket.

## Failure mapping

| Adapter error | STORAGE adapter | TRANSPORT adapter |
| --- | --- | --- |
| `ClassifiedFailureException(f)` | `f` | `f` |
| `SocketTimeoutException`, `TimeoutException` | `TIMED_OUT` | `TIMED_OUT` |
| Unknown host, connect, no route | `STORAGE_UNAVAILABLE` | `OFFLINE` |
| Missing file (`NoSuchFileException`, `FileNotFoundException`) | `NOT_FOUND` | `NOT_FOUND` |
| Character decoding | `INVALID_INPUT` | `INVALID_INPUT` |
| `SecurityException` | `STORAGE_UNAVAILABLE` | `UNAUTHORIZED` |
| Any other `IOException` or exception, including other timeout types | `STORAGE_UNAVAILABLE` | `SERVICE_UNAVAILABLE` |

A frozen document that is malformed, has an unsupported version or does not match its schema
crosses the boundary as `INVALID_INPUT`, with no parser text. A stream that fails partway
through a read is reported as the adapter's unavailable state, not `INVALID_INPUT`. The shared
`BoundedJsonReader` drops the original exception, so a timeout during the read shows as
unavailable rather than `TIMED_OUT`; only a timeout raised by the opener keeps `TIMED_OUT`.

## Tests

`AnalysisDispatcherTest` drives a controlled adapter with the test thread as the delivery
context and a separate named worker thread. It covers success, typed failure, explicit retry,
an out-of-order older response, a late delivery for a superseded ticket, cancellation before and
during work, stale cancels, `close`, a rejected worker, and both execution-context guards.
`AnalysisFailureBoundaryTest` pins the mapping above. `FrozenDocumentSourcesTest` reads the
pinned contract examples through the existing decoders and checks rejection, stream closing,
storage errors, a stream that fails mid-read, and cancellation.

## Still open for #58

- Draft and library adapters over `LocalDraftStore` and the saved-draft analysis path.
- Wiring the preview Activity and screens to the dispatcher (main-thread delivery, closing on
  Activity destroy) and screen-level checks against controlled adapters. `PreviewDraftAnalysis`
  already has its own worker dispatch over the same coordinator; that wiring should move it onto
  `AnalysisDispatcher` or state which path the screens use.
- A remote transport adapter, which waits on the published API contract and research #40.
- The #21 and #48 prerequisite outputs and the `02.04.md` receiving review named in the issue.

No live service, emulator, installed-device or release result is claimed here.
