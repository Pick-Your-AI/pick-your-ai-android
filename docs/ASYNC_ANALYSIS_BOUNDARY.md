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

## Network primitives stay behind the transport boundary

`core/src/main/kotlin/ai/pickyour/core/network/` holds the only network transport,
`PolicyHttpsClient` (#89). It admits each request and redirect through `EndpointPolicy` and
`RedirectPolicy`, applies the timeouts, and returns every failure as a typed `TransportResult`.
A remote adapter for this boundary has to go through it, so its failures reach the table above
as typed values and its work runs on the dispatcher's worker, not wherever a screen calls it.

`scripts/check_network_boundary.py` keeps that true. Outside that one package it rejects, in
`core/src/main` and `preview/src/main`:

| Rule | Rejected |
| --- | --- |
| `url-connection` | `URLConnection` and its HTTP/HTTPS/JAR forms, `openConnection`, `openStream`, `toURL()`, `java.net.URL` |
| `socket` | Sockets, any `*SocketFactory`, `SSLContext`/`SSLEngine`, socket and datagram channels |
| `dns-or-address` | `InetAddress` (and its v4/v6 forms), `InetSocketAddress` |
| `http-client-library` | `java.net.http`, `android.net.http`, OkHttp, Retrofit, Ktor client, Volley, Apache HTTP, Cronet, gRPC, any `HttpClient` |
| `wildcard-network-import` | Star imports of `java.net`, `java.net.http`, `javax.net`, `javax.net.ssl`, `android.net`, `android.net.http` or `android.webkit`, which would hide where a bare call such as `URL(raw).getContent()` comes from |
| `webview-or-download` | `android.webkit`, `WebView`, `DownloadManager` |
| `process-network-default` | `CookieHandler`, `CookieManager`, `ResponseCache`, `ProxySelector`, `java.net.Authenticator`, and the process-wide URL handler, TLS socket factory and hostname verifier setters the client relies on |

Exception types used for failure mapping (`SocketTimeoutException`, `UnknownHostException`,
`ConnectException`, `NoRouteToHostException`) and text-only types (`java.net.URI`,
`URLEncoder`, `URLDecoder`, `android.net.Uri`) stay allowed. The allowance is the exact
directory, so a `network2` package or a Preview package named `network` gets none. Comments
and string literals are ignored, but code inside a `${...}` template is checked. Findings name
only the file, line and rule, and an empty or unreadable tree fails closed. So does a missing
`core/src/main` or `preview/src/main`, and any other non-test source set that holds Kotlin or
Java source, such as the planned `data` module or a `preview/src/debug` build-type set, until
it is added to the checked roots. Test source sets (`test*`, `androidTest*`) are not shipped
and are skipped; a resource-only set such as `config/src/main` needs no entry.
`scripts/tests/test_android_network_boundary.py` proves each rule by running the script against
fixture trees and the real repository, and runs in the existing `test_android*.py` CI step.

This is a source check only. It does not inspect third-party libraries, reflection, the
platform, a release build or a device, and it does not show that network work stays off the
UI thread at runtime. That still needs the screen wiring and execution-context checks below.

## Still open for #58

- Draft and library adapters over `LocalDraftStore` and the saved-draft analysis path.
- Wiring the preview Activity and screens to the dispatcher (main-thread delivery, closing on
  Activity destroy) and screen-level checks against controlled adapters. `PreviewDraftAnalysis`
  already has its own worker dispatch over the same coordinator; that wiring should move it onto
  `AnalysisDispatcher` or state which path the screens use.
- A remote transport adapter, which waits on the published API contract and research #40.
- The #21 and #48 prerequisite outputs and the `02.04.md` receiving review named in the issue.

No live service, emulator, installed-device or release result is claimed here.
