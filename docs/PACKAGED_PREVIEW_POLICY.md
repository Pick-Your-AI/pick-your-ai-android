# Packaged preview manifest and backup policy

This check supplies partial implementation evidence for [Android #89](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/89)
and its [CI baseline #59](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/59).
The adopted guest preview has no permission grant or remote service. It separately
supports explicit text-only diagnostic sharing through the system chooser. Its source
manifest disables cleartext traffic and backup and exposes only its launcher Activity.
A source review alone does not show whether manifest merging
or resource packaging preserved those declarations in the produced APK.

`scripts/check_preview_policy.py` reads the **binary manifest and referenced backup
resource in the exact built APK** using the pinned SDK Build Tools 35.0.0 AAPT2.
It fails if the declarations differ from the reviewed synthetic-preview boundary.
It does not modify the app, artifact, SDK, permissions, emulator or device.

## What is checked

| Packaged boundary | Required observation |
| --- | --- |
| Identity | Experimental package `ai.pickyour.android.preview`, version `0.0.1-synthetic` / code 1 and the adopted minimum/target SDK 26/35 |
| Manifest entries | One SDK declaration and one application; no requested/declared permissions, instrumentation, queries or additional root entries |
| Components | Only `PreviewActivity`, explicitly exported with the accepted `singleTop` launch mode, exactly the MAIN action and LAUNCHER category; no service, receiver, provider, alias, second Activity or inbound data filter |
| Application policy | Debuggable preview, `allowBackup=false`, `fullBackupContent=false`, `usesCleartextTraffic=false`; unreviewed application attributes, including network-security or backup-agent overrides, fail |
| Backup resource binding | The exact `dataExtractionRules` resource ID resolves to the single default `res/xml/backup_rules.xml` file; aliases, alternate resource IDs and configuration overrides fail |
| Backup declarations | Both cloud-backup and device-transfer exclude the root of all nine currently configured credential/device storage domains, without duplicate domains or narrowed paths |
| Artifact identity | APK bytes and SHA-256 match the existing runtime inventory; its recorded commit/tree match the clean checkout both before and after tool work; APK and inventory are unchanged through inspection |

Every accepted Android-qualified attribute must also carry its exact API 35
framework resource ID. Missing, zero or mismatched IDs cannot be replaced by a
safe-looking attribute name in AAPT2 output. Unqualified attributes cannot carry
framework IDs, and unexpected namespaces fail. Android's compiled attribute
lookup uses the resource ID; the package parser defaults `allowBackup` to true
when that framework attribute is absent. This binding prevents an unrecognized
compiled attribute from being reported as the explicit backup prohibition.
Framework IDs must also appear in strictly increasing order within each element,
because Android's attribute lookup advances through that ordered sequence. The
separate unqualified backup attributes remain valid and do not reset this order.

The fixed policy also checks each framework attribute's compiled value kind before
decoding strings. A reference-looking string is not an Android resource reference;
quoted `false` and decimal strings cannot replace compiled booleans or integers.
In particular, `dataExtractionRules` must be a reference and `fullBackupContent`
must be the explicit compiled boolean prohibition. The label's existing literal
string or resource-reference forms remain valid. Other existing value constraints
still apply after this kind check.

This is intentionally a fixed preview policy. A new feature, permission, component,
SDK pin or resource configuration needs its own source/design review and an explicit
policy update. The script is not a general Android manifest validator or release policy.
The default-empty external source-host policy and the OS/browser boundaries in the
[data inventory](security/DATA_INVENTORY_AND_THREAT_MODEL.md) retain their separate rules.

## Reproduce and retain evidence

First build and write the [runtime inventory](RUNTIME_INVENTORY.md) from a clean
committed checkout using the documented JDK 21 and Android SDK:

```sh
./gradlew --no-daemon --dependency-verification=strict \
  --init-script scripts/runtime_inventory.init.gradle.kts -PandroidPreview=true \
  :core:check :preview:assembleDebug :preview:lintDebug \
  :preview:testDebugUnitTest runtimeInventory
python -m unittest discover -s scripts/tests -p 'test_preview_policy.py'
python scripts/check_preview_policy.py \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2"
python scripts/check_preview_policy_guards.py \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2" \
  --android-jar "$ANDROID_HOME/platforms/android-35/android.jar"
```

Use `--offline` for Gradle when the locked, checksum-verified dependencies already
exist. The policy driver adds no dependency, permission or SDK download. Each tool
command has a 30-second deadline; failed, malformed or over-budget output cannot
produce a passing receipt. Binary-inspection stderr and arbitrary compiled string
values do not enter the policy report. The SDK's successful version command writes
to stderr; only its validated version string is accepted from that stream.
A failed current inspection removes an admitted previous policy receipt before
starting. The policy, packaged-policy guard and
[environment configuration](ENVIRONMENT_CONFIGURATION.md) commands share a fixed
receipt boundary for `build/inventory/preview-policy.json`,
`build/inventory/preview-policy-guards.json` and
`build/inventory/environment-configuration.json`. Existing `build` and
`inventory` entries must be ordinary directories; an existing receipt must be a
singly linked regular file. A symlink, hardlink, directory or other nonregular
destination is rejected before inspection or deletion, preserving the unsafe
entry and any unrelated target. Environment `--source-only` does not touch a
receipt.

After successful inspection, the destination is checked again and a complete
JSON document is written to a private sibling temporary file before replacement.
Serialization or replacement failure removes that temporary file and cannot
publish a new passing receipt. These checks assume the canonical checkout and its
output namespace remain stable during filesystem operations; they do not claim
protection against hostile concurrent directory replacement or power-loss
durability. Real-filesystem controls, including changes made between inspection
and publication, run with:

```sh
python -m unittest discover -s scripts/tests -p 'test_preview_policy.py'
```

The packaged guard admits its output before Git/tool metadata or fixture work.
Its real AAPT2 positive and eleven negative cases remain unchanged. The same
fixed-name helper also publishes the separate
[runtime source regression](RUNTIME_INVENTORY.md) report; that command admits its
whole fixed evidence set before retiring any member. The destination regressions
replace expensive inspection with controlled results and prohibit native child
commands. They establish filesystem behavior, separately from the actual packaged
fixture and Java-producer checks required by CI.

The existing native CI job executes all three Python commands after producing its
runtime inventory. The existing `android-runtime-inventory-<checkout>` archive retains
`build/inventory/preview-policy.json` and `preview-policy-guards.json` alongside
the APK and runtime inventory. The installed-emulator consumer's separate preview
archive layout is unchanged.

The successful artifact receipt records source commit/tree, runtime-inventory digest,
APK digest/size, AAPT2 version/digest, accepted declarations and digests of the three
tool observations. Its current status must be supported by the successful CI step;
an old artifact or a failed run is not new acceptance. The policy-fixture receipt
separately identifies the SDK tool/platform hashes, disposable package hashes and
expected/observed rejection codes.

## Executable negative controls

The host suite rejects added permissions/components, missing or enabled security
flags, alternate entry actions/data, unreviewed overrides, incomplete/duplicate backup
domains, aliases/configuration overrides, malformed trees and duplicate attributes.
Real temporary Git repositories also demonstrate that a tracked edit or a new HEAD
during inspection cannot receive a passing receipt while APK/inventory bytes remain
unchanged; the unchanged-source positive control still passes.
These assertions are supplemented by actual binary packaging: the AAPT2 guard driver
builds twelve disposable resource APKs with a positive control and eleven single-condition
changes. They add INTERNET, add an exported receiver, enable cleartext traffic, remove
one device-transfer exclusion, or redirect `dataExtractionRules` to a different
resource. Two additional controls change only the compiled `allowBackup` resource-map
entry: one removes its framework ID and one substitutes a different ID while retaining
the displayed name and false value. Both must fail at the attribute-ID boundary.
A third changes only the order of the compiled `allowBackup` and `fullBackupContent`
attribute records. Their valid names, IDs and values cannot conceal broken lookup order.
Three further controls preserve the displayed reference, boolean or integer spelling
while replacing the compiled `dataExtractionRules`, `fullBackupContent` or `launchMode`
value with a real string-pool entry and `TYPE_STRING`. Each must fail at the value-kind
boundary before a decoded string can masquerade as the required compiled value.
Each negative package must reach its exact policy rejection. Those fixtures
contain no application DEX and never install or execute; their result establishes
the exercised binary declaration boundary only.

## Primary references and remaining acceptance

Official Android references checked on 2026-10-18:

- [AAPT2](https://developer.android.com/tools/aapt2) documents compiled resource inspection and the `dump xmltree` / `dump resources` commands.
- [Application manifest attributes](https://developer.android.com/guide/topics/manifest/application-element) define the backup, cleartext and application configuration fields.
- [Auto Backup](https://developer.android.com/identity/data/autobackup) explains the separate backup/device-transfer controls and the OEM-dependent limitations of disabling backup.
- Android 15's [attribute resolver](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/libs/androidfw/AttributeResolution.cpp) matches compiled attributes by framework ID; its [package parser](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/core/java/com/android/internal/pm/pkg/parsing/ParsingPackageUtils.java) consumes those resolved application attributes and defines the backup default.
- Android 15's [resource resolver](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/libs/androidfw/AssetManager2.cpp) resolves only reference-typed values; [TypedArray](https://github.com/aosp-mirror/platform_frameworks_base/blob/android15-release/core/java/android/content/res/TypedArray.java) returns the resolved resource identity instead of interpreting a reference-looking string. The package parser separately consumes `fullBackupContent`'s typed data.

The observed declarations establish neither actual backup exclusion on a device nor
absence of every external transfer. OS input/accessibility services, an explicitly
opened browser and [reviewed diagnostic sharing](LOCAL_DIAGNOSTICS.md) remain separate
surfaces. This check does not exercise TLS/certificate
handling, Keystore/session isolation, seeded-secret logging, physical-device backup,
release signing, store delivery or any of #89's release-build criteria. Those work
packages remain open until their own accepted implementation and actual evidence exist.

## No logging sinks in shipped sources

`scripts/check_logging_sinks.py` (part of #89) rejects any call, callable reference
(such as `::println` or `Throwable::printStackTrace`) or import of `android.util.Log`,
`print`/`println`, `System.out`/`System.err`, `printStackTrace()`, a common logging
framework or a common crash reporter (Firebase Crashlytics, Sentry) in `core/src/main`
and `preview/src/main`. Comments and string literals are ignored, but code inside a
`${...}` string template is checked. Findings name only the file, line and rule, and an
empty or unreadable source tree fails closed. CI runs it through `scripts/tests/test_android_logging_sinks.py`
in the existing `test_android*.py` step. Diagnostics leave the app only through the
[reviewed, consented report](LOCAL_DIAGNOSTICS.md).

The same guard rejects crash and diagnostic side channels, which can carry private draft
content, workload text or exception detail out of the process without a log call. None
ships until a reviewed design that redacts what it carries replaces its rule.

| Rule | Rejected in `core/src/main` and `preview/src/main` |
| --- | --- |
| `crash-handler` | Setting, reading or implementing an uncaught-exception handler (`Thread.setDefaultUncaughtExceptionHandler`, `defaultUncaughtExceptionHandler`, `uncaughtExceptionHandler`, `Thread.UncaughtExceptionHandler`, a `ThreadGroup.uncaughtException` override), where a homemade crash report starts |
| `exit-info` | `ApplicationExitInfo`, `getHistoricalProcessExitReasons` and `setProcessStateSummary`, which keep app-chosen state and crash traces after the process ends |
| `strict-mode` | `StrictMode`, whose penalties write stack traces to logcat or DropBox |
| `dropbox` | `DropBoxManager` and `DROPBOX_SERVICE`, the system's persistent diagnostic store |
| `debug-dump` | `android.os.Debug` and its heap dump, method and native tracing, `dumpService` and JVMTI agent calls; `ActivityManager.setWatchHeapLimit`, whose heap dump the user can share; on-device profiling through `ProfilingManager` or androidx `requestProfiling`; and `kotlinx.coroutines.debug` (`DebugProbes`), which dumps coroutine stacks to standard output |
| `system-trace` | `android.os.Trace`, `TraceCompat`, `androidx.core.os.trace` and `androidx.tracing`, whose section names land in system traces |
| `dumpsys` | A `dump(...)` override and `Dumpable`/`addDumpable`, which put app state into `adb shell dumpsys` output |
| `webview-debugging` | `WebView.setWebContentsDebuggingEnabled`, which opens every WebView's DOM, network and console to `chrome://inspect` |
| `android-log` (also) | `LogPrinter` and main-looper `setMessageLogging`, which write every dispatched message to logcat, and `EventLog`, which writes to logcat's `events` buffer |
| `print-stack-trace` (also) | `Thread.dumpStack()`, which prints the current stack to standard error |
| `crash-reporter` | Crash-reporting, performance-monitoring and session-replay SDKs beyond Crashlytics and Sentry: ACRA, Bugsnag, Instabug, Datadog, New Relic, App Center, Embrace, Raygun, Rollbar, OpenTelemetry, Firebase Performance, Dynatrace, AppDynamics, Splunk RUM, UXCam, Smartlook, LogRocket, Heap, Microsoft Clarity, FullStory, PostHog, Contentsquare, bitdrift, Shake and LeakCanary; and the platform's own `ApplicationErrorReport` / `Intent.ACTION_APP_ERROR` report |

Rules match across line breaks, so a call or declaration split over several lines
(`android.os` / `.Debug` / `.dumpHprofData(p)`, or `override` and `fun dump(` on separate
lines) is still a finding, reported on the line where it starts. After a wildcard import of
`android.os` or `android.util`, any bare `Debug`, `Trace` or `Log` in that file is a
finding too, so no member of those classes ships without a package name the rules can see.

This is a source-level check. It does not inspect third-party libraries, Gradle
dependencies, platform or crash-reporter output, the platform's own crash dialog and
tombstones, a release build or an actual device log. The installed emulator
run adds a device-log check: apart from the harness's own screen dumps, the typed
synthetic draft text must not appear in the `main`, `system`, `crash` or `events` buffer
after the draft is saved or by the end of the run
([EMULATOR_SMOKE.md](EMULATOR_SMOKE.md#saved-draft-text-stays-out-of-the-device-log)).
Crash output, tombstones, release builds and physical devices stay open for #89.

## Certificate and hostname checks stay on

`core/network/PolicyHttpsClient` relies on the platform's default certificate
validation and hostname verification. Its only test seam builds a checking trust manager
from `TrustManagerFactory` over a `KeyStore` of anchors. The network boundary guard in
[ASYNC_ANALYSIS_BOUNDARY.md](ASYNC_ANALYSIS_BOUNDARY.md) keeps network code inside that
package but does not look inside it, so `scripts/check_certificate_validation.py` (part
of #89) checks everywhere, `core/network` included.

| Rule | Rejected in `core/src/main` and `preview/src/main` |
| --- | --- |
| `custom-trust-manager` | `TrustManager`, `X509TrustManager`, `X509ExtendedTrustManager`, `checkServerTrusted`/`checkClientTrusted`, `getAcceptedIssuers`, `InsecureTrustManagerFactory`, trust-all and trust-self-signed strategies |
| `hostname-verifier` | Any `HostnameVerifier` type, property or setter, including allow-all and no-op verifiers |
| `insecure-socket-factory` | `SSLCertificateSocketFactory.getInsecure`, `setTrustManagers`, a builder's `insecure` switch |
| `process-tls-default` | `SSLContext.setDefault`, `setDefaultSSLSocketFactory`, and `Security` provider or property changes |
| `tls-error-bypass` | `onReceivedSslError` and `SslErrorHandler`, the WebView path that can proceed past a bad certificate |

`TrustManagerFactory`, its `trustManagers`, `SSLContext.getInstance(...).init(...)` with
them, and a per-connection `sslSocketFactory` stay allowed, because that is the checking
path. XML in every non-test source set of every module is parsed too: an
`AndroidManifest.xml` whose `android:usesCleartextTraffic` is anything but literal `false`
fails (`manifest-cleartext`), and a `<network-security-config>`, found by its root element
rather than its file name, fails when it permits cleartext (`nsc-cleartext`), trusts
user-installed CAs (`nsc-user-ca`), overrides pins (`nsc-override-pins`) or has
`<debug-overrides>` (`nsc-debug-overrides`; the preview is debuggable, so they would apply
to it). The app ships no network security config today; system anchors, bundled
`@raw` anchors and pin sets stay allowed for a future one.

Comments and string literals are ignored, but code inside a `${...}` template is checked.
Findings name only the file, line and rule; an XML finding names the line of the
element or attribute that broke the rule, not the first one with the same name. An empty tree, a missing `core/src/main` or
`preview/src/main`, another source set with code, or an unreadable or malformed file fails
closed. Test source sets are skipped. `scripts/tests/test_android_certificate_validation.py`
proves each rule against fixture trees, against a copy of the real client with one added
bypass line, and against the real repository, in the existing `test_android*.py` CI step.

This is a source check. It does not inspect third-party libraries, reflection, the
platform trust store, a release build or a device, and it runs no TLS handshake;
`PolicyHttpsClientTest` covers the untrusted-certificate, wrong-name, cleartext and
redirect-downgrade failures. #89's release-build inspection, installed backup/restore,
Keystore/session isolation and receiving review stay open.

## App data stays in private storage

The preview keeps drafts, retained catalog snapshots and the active draft under its own
`filesDir` and `noBackupFilesDir`, and backup is off with every domain excluded. The
APK inspection above proves that for the packaged preview only. `scripts/check_private_storage.py`
(part of #89) checks the source before anything is built, in every module and build type.

| Rule | Rejected in `core/src/main` and `preview/src/main` |
| --- | --- |
| `world-accessible-mode` | `MODE_WORLD_READABLE`, `MODE_WORLD_WRITEABLE` and `MODE_MULTI_PROCESS` |
| `shared-storage` | External files, cache, media and OBB directories, `Environment` external and public directories, `MediaStore` and the public `DIRECTORY_*` names |
| `file-permission-change` | `setReadable`, `setWritable`, `setExecutable`, POSIX permission sets, `chmod` and `fchmod`; private files keep the platform's owner-only mode |
| `file-uri-share` | `FileProvider`, `getUriForFile` and `Uri.fromFile`, which hand an app file to another app |

`filesDir`, `noBackupFilesDir`, `cacheDir`, `MODE_PRIVATE` and the Storage Access
Framework (`ACTION_CREATE_DOCUMENT`, `ACTION_OPEN_DOCUMENT`, where the user picks the
destination and no storage permission is needed) stay allowed. XML in every non-test
source set of every module is parsed too: a manifest fails when it requests or preserves
legacy external storage (`manifest-legacy-storage`), declares a `sharedUserId`
(`manifest-shared-user-id`), asks for a storage or media permission
(`manifest-storage-permission`; one stripped with `tools:node="remove"` is allowed) or
sets `android:allowBackup` to anything but literal `false` (`manifest-backup`). The
platform default is `true`, so a `<module>/src/main` manifest with an `<application>`
must also set it to `false` itself, and must set `android:dataExtractionRules`
(`manifest-data-extraction-rules`), since `allowBackup="false"` does not stop
device-to-device transfer for apps that target Android 12 or later; build-type overlays
inherit both. A FileProvider
`<paths>` file fails when it shares external, media or root paths
(`shared-file-provider-path`); a `<data-extraction-rules>` or `<full-backup-content>` file
fails on any `<include>` (`backup-include`), and when it, or one of its cloud-backup,
device-transfer or cross-platform-transfer modes, excludes nothing
(`backup-without-exclude`), since such a mode backs up everything it can reach. A
`<data-extraction-rules>` file that leaves out its cloud-backup or device-transfer
section fails the same way, because the platform fully enables a missing mode for all
content but `no-backup` and `cache`. A missing cross-platform-transfer section is
allowed, since the platform does not document its default.

Comments, string literals, test source sets and failure handling work as for the
certificate guard, which this guard reuses for shipped XML and line numbers.
`scripts/tests/test_android_private_storage.py` proves each rule against fixture trees,
against a copy of the real `PreviewActivity` with one added shared-storage line, and
against the real repository, in the existing `test_android*.py` CI step.

This is a source check. It does not inspect third-party libraries, reflection, paths
built from strings, a release build or a device, and it runs no backup or restore. The
installed emulator case `saved_draft_refused_by_cloud_backup` (see
[EMULATOR_SMOKE.md](EMULATOR_SMOKE.md)) shows a cloud backup of a saved draft refused on
the installed app. #89's restore and device-transfer evidence, Keystore and
session-secret protection, account-switch isolation and receiving review stay open.

## Typed text stays out of autofill and keyboard learning, and app code never writes the clipboard

Draft titles, workload context, catalog searches, workload answers and every typed
setting are private workload content. Each editable field asks the keyboard for no
personalized learning (`IME_FLAG_NO_PERSONALIZED_LEARNING`) and opts out of autofill
(`View.IMPORTANT_FOR_AUTOFILL_NO`, or `NO_EXCLUDE_DESCENDANTS` on a container), so a
keyboard app is not asked to learn the text and an autofill service is not handed it.
No app code writes to the clipboard, where other apps could read it.
`scripts/check_text_input_privacy.py` (part of #89) keeps that true in the source.

| Rule | Rejected in `core/src/main` and `preview/src/main` |
| --- | --- |
| `editor-unconfigured` | An `EditText`, `AutoCompleteTextView`, `MultiAutoCompleteTextView`, `SearchView`, `TextInputEditText`, AppCompat or `ExtractEditText` construction not configured in place with `.apply { ... }`; a subclass declaration fails the same way until it is reviewed |
| `editor-keyboard-learning` | Such an `.apply` block with no `imeOptions` assignment that keeps `IME_FLAG_NO_PERSONALIZED_LEARNING`; only a plain statement of the block on the editor itself counts, not one inside `if`, `run { }` or a nested editor, the body of a branch on the line before, one after a `return` or `throw`, or one set on another view |
| `editor-autofill` | Such an `.apply` block that does not set `importantForAutofill` to `IMPORTANT_FOR_AUTOFILL_NO` or `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`, counted the same way |
| `editable-text-view` | An `inputType`, `rawInputType` or `keyListener` assignment, or `setInputType`/`setRawInputType`/`setKeyListener`, outside a configured editor's block, which makes a plain `TextView` editable, unless it switches editing off (`TYPE_NULL`, `0` or `null`); compound assignments and `::` references to these setters fail closed |
| `keyboard-learning-assignment` | Any `imeOptions =` or `setImeOptions(...)` that leaves the flag out or masks bits away (`and`, `xor`, `inv()`) |
| `autofill-assignment` | Any `importantForAutofill =` or `setImportantForAutofill(...)` that does not name one of the two opt-out values |
| `autofill-opt-in` | `IMPORTANT_FOR_AUTOFILL_YES` or `_AUTO`, autofill hints, `AutofillManager` and `AutofillValue` |
| `clipboard` | `ClipboardManager`, `CLIPBOARD_SERVICE`, `ClipData`, `ClipDescription`, `primaryClip`/`setPrimaryClip`, Compose's `LocalClipboard`, and the framework's Copy or Cut run from app code (`onTextContextMenuItem(...)`, `android.R.id.copy`/`cut`, accessibility `ACTION_COPY`/`ACTION_CUT`, `KEYCODE_COPY`/`CUT`) |
| `compose-text-field` | Compose `TextField`, `OutlinedTextField`, `BasicTextField` and the `SecureTextField` variants, qualified or not, which need their own reviewed rule |
| `editor-alias` | An import alias or `typealias` for an editable text view, which would hide its constructions from the editor rules |

XML in every non-test source set of every module is parsed too: an editable text element
(an editor tag, `<view class=...>` naming one, or any element with an `android:inputType`
other than `none`, with `numeric`, `digits`, `capitalize` or `inputMethod` set, or with
`editable`, `phoneNumber` or `autoText` set to `true` or a resource reference) must set `android:importantForAutofill` to `no` or `noExcludeDescendants`
(`editor-autofill`) and `android:imeOptions` with `flagNoPersonalizedLearning`
(`editor-keyboard-learning`), and any element with `android:autofillHints` or an
`android:importantForAutofill` of `yes` or `auto` fails (`autofill-opt-in`). A style or
theme `<item>` that sets one of those editing attributes fails outright (`editable-style`). The preview
ships no layout XML today. Comments, string literals, test source sets and failure
handling work as for the certificate guard, whose XML and source helpers it reuses.
`scripts/tests/test_android_text_input_privacy.py` proves each rule and the real
repository in the existing `test_android*.py` CI step, and `PreviewActivityTest` checks
that every editor on the launch screen reports both opt-outs at runtime.

This is a source check. The keyboard flag is a request that an input method may ignore.
The clipboard rule covers app code only: the framework's text selection actions (Copy,
Cut, Share and process-text apps) stay on every editor, so a user can still copy typed
text themselves, and on the supported API 26-28 range other apps can read the clipboard.
Removing those actions would need its own decision and rule. The guard does not inspect
third-party libraries, reflection, OS accessibility services, a release build or a device.
