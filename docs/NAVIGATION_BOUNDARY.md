# External navigation boundary

## Incoming entry and local recovery (#76, partial)

The exported diagnostic Activity accepts an ordinary launcher `ACTION_MAIN` or
an explicit component launch with no action, provided there is no data URI, MIME
type, ClipData or selector. Other actions and those payload envelopes show a
generic unsupported-entry message. The preview does not interpret extras as a
route, draft identity or imported content, read a supplied content URI, echo the
payload or forward it to another app. It declares no incoming link/share filters.

A rejected cold entry does not load the active local draft or acquire its save
authority. The local library and new-draft actions remain available. Selecting
a library row still requires the existing switch confirmation and successful
read/active-pointer commit before the selected draft becomes editable. Creating
a draft still uses a new local identity and the same verified open path. Failed
or cancelled recovery leaves the entry unresolved. Merely editing the unbound
form or retrying the launcher cannot silently bind it to the previous draft.

An unsupported warm entry leaves the current editor, pending fields, draft ID,
saved baseline and any ongoing storage operation unchanged. Its visible error is
separate from saved/saving/failed status. A normal warm launcher event preserves
the editor too. The manifest uses `singleTop` to reuse the Activity when it is
already at the top of the target task. `onNewIntent` handles that incoming event
without launching a second editor. This does not promise a global singleton
across tasks, windows or caller-supplied flags.

Saved instance state carries the unresolved-entry and visible-error decisions,
alongside the existing bounded local editing checkpoint. Recreation of an
unresolved entry cannot acquire the active draft. After an explicit successful
local recovery, recreation restores that local selection rather than replaying
the consumed external request. The normal baseline check still determines save
authority; the route checkpoint never acknowledges a durable write. Raw incoming
URLs, content and extras are not copied into the app's saved-state Bundle.

Back retains Android's normal task behavior. In a cold rejected entry it returns
through the calling task or the platform's root-launcher behavior; there is no
synthetic editor back stack. In a warm rejected entry the current editor remains
the same Activity. Dialogs keep their existing cancellation and captured-authority
guards. Actual task routing and Back behavior require the installed cases below.

Primary references checked 2026-10-18: Android's [tasks and back stack](https://developer.android.com/guide/components/activities/tasks-and-back-stack)
defines `singleTop`, its per-task limit, caller flags and version-dependent root
Back behavior; the [Activity `onNewIntent` API](https://developer.android.com/reference/android/app/Activity#onNewIntent(android.content.Intent))
defines delivery to a reused Activity. The existing JDK21/Gradle8.11.1/AGP8.9.2,
compile/target35 and min26 preview pins are unchanged.

`IncomingEntryTest` has seven mandatory paused-looper cases. The original case
failed on main `8162a5571147874635d3139e73a171a1077a6d2b`: after saving and destroying
the prior Activity, an unsupported `ACTION_VIEW` silently displayed `previous
local draft` instead of an unbound editor. The unchanged case passes with this
correction. Additional cases cover seven unsupported action/envelope variants,
warm pending title/objective/exact decimal restoration and subsequent save,
ordinary cold/warm launches, blocked recreation/launcher retry, selected-library
recovery and new-identity recovery. They use the actual serial worker and local
storage, asserting source baselines, active identities and absence of forwarding.
These are Android simulations, not installed launch, process-kill or task-stack
acceptance. Run the opt-in native checks in [ANDROID_PREVIEW.md](ANDROID_PREVIEW.md).

Local verification on the stated base passed unsigned assembly, lint and all
128 native cases in six actual XML reports with no failures, errors or skips.
All five required native workflow report programs ran against those reports.
Lint reported fourteen warnings and no errors. The unsigned APK SHA-256 was
`3773d7195d30a2e3ed382fda834ff75cfa1402a75ec5db1575298a4ef3053386`;
its 113 packaged entries match the retained main artifact's entry set, with only
the two affected DEX files, manifest and string resource table changed. The
candidate's hosted checks and reviewed main delivery remain separate receipts.

The [library/lifecycle criterion audit](LIBRARY_LIFECYCLE_AUDIT.md) preserves all
#76/#86 criteria and missing evidence. Stable supported catalog, builder, library,
comparison and shared-entry routes are still incomplete. This correction supplies
no shared-build route format, verified Android App Link, remote object access,
revocation behavior or production import. Those require their existing contracts
and receiving tests; a fail-closed unsupported state does not complete #76.

## Outgoing source policy

Partial implementation for Android #31, #97 and #124. `ExternalLinkPolicy` is a
pure JVM policy that accepts a candidate only for an exact configured ASCII HTTPS
host, with no userinfo and only the default TLS port. It checks length before
parsing and rejects ambiguous authorities, privileged schemes, backslashes,
non-ASCII display controls and malformed escapes. Result diagnostics do not echo
the destination or its potentially private query parameters. No host is trusted
by default; the application must supply its reviewed source host set.

The policy follows the parsed scheme and complete host validation described in
[Android's unsafe URI loading guidance](https://developer.android.com/privacy-and-security/risks/unsafe-uri-loading),
consulted 2026-10-18. It is deliberately stricter than generic URI syntax. Unicode
paths must be percent-encoded; arbitrary external sites and non-default ports are
not supported by this bounded policy.

| Criterion | Executable evidence | Remaining gap |
| --- | --- | --- |
| #31 untrusted external navigation / malformed input | `ExternalLinkPolicyTest`: hostile schemes, spoofed hosts, userinfo, encoded authority, whitespace/control, lengths; valid adjacent URLs. Simulated Activity cases reject hostile source URIs before any Intent dispatch. | Installed external-handler/document flows and release-candidate security review |
| #97 safe source-link opening | Exact allowlist; immutable source selection; complete URL confirmation; current-owner and single-use dispatch; recoverable missing/restricted handler. | Reviewed real source host configuration and installed browser/handler behavior |
| #124 hostile URL handling | Early syntax/authority rejection | Verified Android App Links, domain/certificate association, share authorization, cold/warm navigation, revoke behavior and install-free fallback |

A candidate is not a safety, evidence, source-rights or authorization verdict.
Opening it still requires a user action. An external browser controls its later
redirects; this policy makes no redirect-confinement promise. Future controlled
HTTP or WebView adapters must separately validate each redirect and never treat
this browser policy as an SSRF filter. The core policy performs no DNS resolution,
network, browser launch, WebView, Intent, fetch or draft mutation.

## Android source-navigation adapter

`CatalogSourceNavigation` connects the policy to the Android detail dialog through
**Review sources**. It keeps the immutable selected item/version/snapshot and
provenance ordering, shows at most eight rows per page, and exposes all remaining
records through explicit previous/next actions. Row text uses the existing bounded
literal escaping; a truncated row cannot serve as navigation consent.

Only a permitted source can open a confirmation. That confirmation displays the
full outgoing URL (up to the policy's 4,096-character limit) and its parsed host,
and explains that Android chooses an external handler which can use its own
session and follow redirects. The HTTPS scheme is normalized to lowercase for
Android matching; authority, encoded path, query and fragment are unchanged. The
recorded source string remains unchanged in the detail projection.

The confirmation checks the captured Activity, draft baseline/identity and catalog
snapshot again, then revalidates the exact source immediately before dispatch.
Cancelled, dismissed, replaced or retired dialogs have no authority; a retained
confirmation can dispatch at most once. No source URI is auto-opened on catalog
load, detail viewing, source selection, cancellation or Activity recreation.

Dispatch constructs a fresh `ACTION_VIEW` Intent with `CATEGORY_BROWSABLE` and only
the confirmed HTTPS URI. It does not parse an Intent from source text, attach
draft fields, extras, ClipData, a selector/component, or URI-grant flags. The
adapter performs no in-app network request or WebView load. `ActivityNotFoundException`
and `SecurityException` produce a generic recoverable message without logging
platform exception text; another attempt requires a new source choice and confirmation.

The application supplies **no trusted hosts** in this synthetic preview. Tests
inject `docs.example.com` explicitly; that test configuration does not become an
application trust decision or alter frozen catalog examples. Source-host
configuration must be reviewed with the actual published catalog before enablement.

The implementation follows Android's [URL handling and package visibility
guidance](https://developer.android.com/training/package-visibility/use-cases#open-urls),
checked 2026-10-18: start the Intent and handle an unavailable receiver without
adding package-visibility queries. Android can choose a browser, another matching
app, or a disambiguation dialog; this adapter does not promise a particular browser.
The [Uri API](https://developer.android.com/reference/android/net/Uri#normalizeScheme())
defines the scheme-only normalization. Manifest permissions, exported components,
package visibility and signing configuration remain unchanged.

Eight required paused-looper Activity cases exercise the actual detail entry point
for absent sources and the configured adapter for full consent, exact Intent
content, cancellation/replay, hostile/unconfigured sources, paging, unavailable
and restricted handlers, changed authority, recreation and long URL presentation.
These are JVM Android simulations; they establish neither a real browser launch,
installed-app recovery, redirect confinement, source rights nor full issue acceptance.

Run `./gradlew --no-daemon :core:check :core:assemble` and the checks in
[CORE_FOUNDATION.md](CORE_FOUNDATION.md). JVM evidence does not establish device or
App Links completion. Canonical acceptance records remain in `pickyour.ai` at
`docs/delivery/android/work-packages/14.05.md`, `07.03.md` and `11.06.md`;
parent coordination should transfer this partial evidence without closing issues.

## Only the reviewed adapters leave the app (#89, partial)

`scripts/check_outgoing_navigation.py` keeps three explicit, one-use exits the only ways
the app hands work to another app: the source-navigation adapter above, the fixed
project page in [SUPPORT_HELP.md](SUPPORT_HELP.md) and the text-only report in
[LOCAL_DIAGNOSTICS.md](LOCAL_DIAGNOSTICS.md). It runs through
`scripts/tests/test_android_outgoing_navigation.py` in the existing `test_android*.py`
CI step.

| Rule | Rejected in `core/src/main` and `preview/src/main` |
| --- | --- |
| `webview` | Any `android.webkit` or `androidx.webkit` type, a JavaScript bridge, `evaluateJavascript`, `loadUrl` or enabling JavaScript |
| `custom-tab` | Custom Tabs, Trusted Web Activities and `launchUrl` |
| `broadcast` | Sending (ordered, sticky and sticky-ordered too) or registering for a broadcast, a `BroadcastReceiver`, `LocalBroadcastManager` |
| `pending-intent` | `PendingIntent` and `PendingIntentCompat` |
| `intent-from-text` | `Intent.parseUri`, `Intent.getIntent` and the intent URI schemes |
| `uri-from-text` | `Uri.parse`, `Uri.fromParts`, `Uri.fromFile`, `Uri.withAppendedPath`, `Uri.Builder`, `toUri`, `buildUpon`, `FileProvider`, `ContentUris` and `DocumentsContract`, except `Uri.parse(<candidate>.link.uri.toString())` in a browser adapter |
| `import-alias` | An `import android…`, `androidx…` or `java.net… as <alias>`, or a `typealias` of an Android type, `Uri`, `Intent`, `Context`, `Activity`, `ComponentName`, `PendingIntent` or `WebView`, so a renamed class cannot slip past the name-based rules |
| `intent-construct` | Building an Intent outside the three adapters (`Intent(...)`, `new Intent(...)`), and anywhere `::Intent`, `Intent::class`, `Intent.make*`, `cloneFilter`, `clone()`, `getParcelable*<Intent>` or a package's launch Intent, so no Intent is taken out of an incoming one |
| `component-launch` | Starting an activity or service, `navigateUpTo`, `startNextMatchingActivity`, binding a service, an activity-result launcher, `ShareCompat` or a chooser; inside an adapter, anything but its reviewed `launch` default (`{ activity.startActivity(it) }`) and, in `LocalDiagnostics`, `launch(Intent.createChooser(send, …))` |
| `intent-pass-through` | In an adapter, anything that takes an Intent from outside: an `Intent` or `android.content.Intent` parameter, property, return type, cast (`as`, `as?`) or type check (`is`), an `(Intent) -> …` function type other than the reviewed `launch`, `List<Intent>`, the Activity's own `intent`, or a `launch(...)` of anything but the adapter's own Intent. That Intent's origin is checked too: a browser adapter's `intent` may only be declared as `val intent = Intent(Intent.ACTION_VIEW, <admitted link>)` and only read by `launch(intent)`; `LocalDiagnostics`' `send` only as `val send = Intent(Intent.ACTION_SEND)` and only read by `Intent.createChooser(send, …)`, and each read must sit inside the `{ }` block of the local declaration before it, in the same function (a class-level `val` does not count), so no cast, parameter, property, reassignment or receiver scope can stand in for it. A scope function on the Activity or a Context (`activity.run`, `apply`, `let`, `also`, `with(activity)` and the like), where a bare `intent` would be the Activity's own incoming Intent, is a finding too |
| `outbound-payload` | In an adapter, anything beyond its reviewed Intent: extras of any kind (`put*Extra*`, `replaceExtras`, `fillIn`), package, component, `ComponentName`, class name, selector, ClipData, flags, data, action, a category other than `CATEGORY_BROWSABLE` (none at all in `LocalDiagnostics`), URI grants or another send action; any `Intent(...)` in a browser adapter other than `Intent(Intent.ACTION_VIEW, Uri.parse(<candidate>.link.uri.toString())[.normalizeScheme()])`, written in place, and any in `LocalDiagnostics` other than `Intent(Intent.ACTION_SEND)` |
| `adapter-contract` | `LocalHelp` or `CatalogSourceNavigation` without `ExternalLinkPolicy`, `LinkDecision.Candidate` and a `CATEGORY_BROWSABLE` for each `ACTION_VIEW`; `LocalDiagnostics` without `ACTION_SEND`, `EXTRA_TEXT` and exactly one `type = "text/plain"` in code (a comment quoting it does not count), or with any `ACTION_VIEW` |
| `missing-adapter` | A listed adapter file that no longer exists, so the list cannot outlive the code it allows |

The browser adapters are `LocalHelp` and `CatalogSourceNavigation`; the text-only
share adapter is `LocalDiagnostics`. Moving or adding an exit means changing the guard's
list in review, with its own tests. Comments and string literals are ignored, but code
inside a `${...}` template is checked. Findings name only the file, line and rule. An
empty tree, a missing configured root, another source set with code, or an unreadable
file fails closed; test source sets are skipped. The tests run every rule against
fixture trees that carry copies of the real adapters, and tamper with those copies to
prove each adapter rule.

This is a source check. It does not inspect third-party libraries, reflection, a
release build or a device. The packaged manifest's components and filters stay with
[PACKAGED_PREVIEW_POLICY.md](PACKAGED_PREVIEW_POLICY.md). It cannot prove that the value
passed to the allowed `Uri.parse` came from the policy rather than another object of
the same shape; the adapters' own paused-looper Activity cases (above, and in the two
linked documents) cover the actual dispatch.
Installed browser and handler behavior, verified App Links and #89's release-build
inspection and receiving review stay open.
