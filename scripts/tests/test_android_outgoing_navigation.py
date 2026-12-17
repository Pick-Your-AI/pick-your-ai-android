"""Tests for scripts/check_outgoing_navigation.py (part of #89).

Stdlib unittest only. The file is named test_android_* so the existing CI step in
.github/workflows/core.yml (`python -m unittest discover -s scripts/tests -p
'test_android*.py'`) runs it with no workflow edit. Each rule is proven by running the
real script in a subprocess against a fixture tree in a TemporaryDirectory, or against
the real repository, so a rule only counts when the script actually fails. Fixture
trees carry copies of the three real adapters, so their reviewed shape is what passes.
"""

from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
CHECKER = REPO_ROOT / "scripts" / "check_outgoing_navigation.py"
PREVIEW = "preview/src/main/kotlin/ai/pickyour/android/preview"
HELP = f"{PREVIEW}/LocalHelp.kt"
SOURCES = f"{PREVIEW}/CatalogSourceNavigation.kt"
DIAGNOSTICS = f"{PREVIEW}/LocalDiagnostics.kt"
ADAPTERS = (HELP, SOURCES, DIAGNOSTICS)
CORE = "core/src/main/kotlin/ai/pickyour/core/preview/Sample.kt"
SCREEN = f"{PREVIEW}/Sample.kt"
CLEAN = "package ai.pickyour.android.preview\n\nfun clean(): Int = 1\n"

# One violating line per rule, all made-up code that never runs.
CASES = {
    "webview": (
        "val view = WebView(context)",
        "import android.webkit.WebView",
        "import androidx.webkit.WebViewAssetLoader",
        "view.webViewClient = object : WebViewClient() {}",
        "view.webChromeClient = WebChromeClient()",
        "view.settings.javaScriptEnabled = true",
        "settings.setJavaScriptEnabled(true)",
        "view.addJavascriptInterface(bridge, \"app\")",
        "view.evaluateJavascript(script, null)",
        "view.loadUrl(link)",
        "view.loadDataWithBaseURL(base, html, null, null, null)",
        "val s: WebSettings = view.settings",
    ),
    "custom-tab": (
        "CustomTabsIntent.Builder().build().launchUrl(context, uri)",
        "import androidx.browser.customtabs.CustomTabsIntent",
        "val twa = TrustedWebActivityIntentBuilder(uri)",
    ),
    "broadcast": (
        "context.sendBroadcast(intent)",
        "context.sendOrderedBroadcast(intent, null)",
        "context.sendStickyOrderedBroadcast(intent, receiver, null, 0, null, null)",
        "context.sendStickyOrderedBroadcastAsUser(intent, user, receiver, null, 0, null, null)",
        "context.registerReceiver(receiver, filter)",
        "context.unregisterReceiver(receiver)",
        "class Listener : BroadcastReceiver() {",
        "LocalBroadcastManager.getInstance(context).sendBroadcast(intent)",
    ),
    "pending-intent": (
        "val p = PendingIntent.getActivity(context, 0, intent, 0)",
        "import android.app.PendingIntent",
        "val p = PendingIntentCompat.getBroadcast(context, 0, intent, 0, false)",
    ),
    "intent-from-text": (
        "val i = Intent.parseUri(text, Intent.URI_INTENT_SCHEME)",
        "val i = Intent.getIntent(text)",
        "val parse = Intent::parseUri",
        "val flags = Intent.URI_ANDROID_APP_SCHEME",
    ),
    "uri-from-text": (
        "val u = Uri.parse(raw)",
        "val u = android.net.Uri.parse(draft.link)",
        "val u = Uri.fromParts(\"mailto\", who, null)",
        "val u = Uri.Builder().scheme(\"https\").build()",
        "val u = raw.toUri()",
        "val u = base.buildUpon().appendQueryParameter(k, v).build()",
        "val parse = Uri::parse",
        "val u = Uri.fromFile(File(dir, name))",
        "val u = Uri.withAppendedPath(base, name)",
        "val from = Uri::fromFile",
        "val u = FileProvider.getUriForFile(context, authority, file)",
        "val u = ContentUris.withAppendedId(base, id)",
        "val u = DocumentsContract.buildDocumentUri(authority, id)",
    ),
    "import-alias": (
        "import android.net.Uri as U",
        "import android.content.Intent as I",
        "import androidx.core.net.toUri as link",
        "import java.net.URI as Address",
        "typealias U = android.net.Uri",
        "typealias Link = Uri",
        "typealias Starter = Context",
    ),
    "intent-construct": (
        "val i = Intent(Intent.ACTION_VIEW, uri)",
        "val i = Intent(context, Other::class.java)",
        "Intent i = new Intent(context, Other.class);",
        "val make = ::Intent",
        "val i = Intent.makeMainActivity(component)",
        "val i = packageManager.getLaunchIntentForPackage(name)",
        "val i = incoming.cloneFilter()",
        'val next = incoming.getParcelableExtra<android.content.Intent>("next")',
        'val next = incoming.getParcelableExtra<Intent>("next")',
        'val next = incoming.getParcelableExtra("next", Intent::class.java)',
        "val copy = incoming.clone()",
    ),
    "component-launch": (
        "activity.startActivity(intent)",
        "activity.startActivityForResult(intent, 1)",
        "activity.startActivities(arrayOf(intent))",
        "context.startService(intent)",
        "context.startForegroundService(intent)",
        "context.bindService(intent, connection, 0)",
        "val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) {}",
        "val chooser = Intent.createChooser(intent, title)",
        "activity.startIntentSender(sender, null, 0, 0, 0)",
        "activity.navigateUpTo(intent)",
        "activity.startNextMatchingActivity(intent)",
        "ShareCompat.IntentBuilder(activity).setType(t).startChooser()",
    ),
}


def run(root: Path) -> subprocess.CompletedProcess[str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith("PYTHON")}
    return subprocess.run([sys.executable, "-I", str(CHECKER), "--root", str(root)],
                          capture_output=True, text=True, timeout=60, env=env, check=False)


def real(relative: str) -> str:
    return (REPO_ROOT / relative).read_text(encoding="utf-8")


def replace_once(text: str, old: str, new: str) -> str:
    """Edit a copy of a real adapter, failing loudly if the adapter's shape moved."""
    if text.count(old) < 1:
        raise AssertionError(f"adapter text moved; update this test: {old!r}")
    return text.replace(old, new, 1)


class OutgoingNavigationTest(unittest.TestCase):
    def tree(self, files: dict[str, str | None], adapters: bool = True) -> Path:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        for configured in ("core/src/main", "preview/src/main"):
            (root / configured).mkdir(parents=True, exist_ok=True)
        merged: dict[str, str | None] = {a: real(a) for a in ADAPTERS} if adapters else {}
        merged.update(files)
        for relative, text in merged.items():
            if text is None:
                continue
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        return root

    def assert_clean(self, files: dict[str, str | None]) -> None:
        result = run(self.tree(files))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def assert_finding(self, files: dict[str, str | None], where: str, rule: str) -> None:
        result = run(self.tree(files))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(f"{where}:", result.stderr)
        self.assertIn(f": {rule}", result.stderr)

    def test_real_repository_is_clean_and_names_its_adapters(self) -> None:
        for adapter in ADAPTERS:
            self.assertTrue((REPO_ROOT / adapter).is_file(), f"{adapter} moved; update the guard")
        result = run(REPO_ROOT)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("3 reviewed adapters", result.stdout)

    def test_the_real_adapters_pass_unchanged(self) -> None:
        self.assert_clean({SCREEN: CLEAN})

    def test_every_rule_rejects_each_line_in_core_and_preview(self) -> None:
        for rule, lines in CASES.items():
            for line in lines:
                for where in (CORE, SCREEN):
                    with self.subTest(rule=rule, line=line, where=where):
                        self.assert_finding({where: f"{CLEAN}\nfun f() {{\n    {line}\n}}\n"}, where, rule)

    def test_java_and_kts_sources_are_checked_too(self) -> None:
        for name in ("Sample.java", "sample.kts"):
            with self.subTest(name=name):
                relative = f"core/src/main/kotlin/ai/pickyour/core/{name}"
                self.assert_finding({relative: "class A { void f() { context.sendBroadcast(i); } }\n"},
                                    relative, "broadcast")

    def test_adapters_may_launch_but_still_get_the_shared_rules(self) -> None:
        # The launch itself is the reviewed exit; a WebView or broadcast there is still a finding.
        for adapter in ADAPTERS:
            with self.subTest(adapter=adapter):
                tampered = real(adapter) + "\nprivate fun leak(c: android.content.Context) = c.sendBroadcast(null)\n"
                self.assert_finding({adapter: tampered}, adapter, "broadcast")

    def test_only_the_admitted_link_may_become_a_uri(self) -> None:
        help_text = real(HELP)
        self.assert_finding({HELP: replace_once(help_text, "Uri.parse(accepted.link.uri.toString())",
                                                "Uri.parse(destination.url)")}, HELP, "uri-from-text")
        sources = real(SOURCES)
        self.assert_finding({SOURCES: replace_once(sources, "Uri.parse(accepted.link.uri.toString())",
                                                   "Uri.parse(raw)")}, SOURCES, "uri-from-text")
        # The diagnostics adapter sends text only and may not build a Uri at all.
        self.assert_finding({DIAGNOSTICS: real(DIAGNOSTICS) + "\nval u = Uri.parse(x.link.uri.toString())\n"},
                            DIAGNOSTICS, "uri-from-text")

    def test_browser_adapters_add_nothing_to_the_view_intent(self) -> None:
        anchor = ".addCategory(Intent.CATEGORY_BROWSABLE)"
        additions = (
            '.putExtra("draft", title)',
            ".putExtras(bundle)",
            '.setPackage("com.example.browser")',
            ".setComponent(component)",
            '.setClassName(activity, "X")',
            ".addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)",
            ".setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)",
            ".setSelector(other)",
            ".apply { clipData = ClipData.newRawUri(null, uri) }",
            ".apply { data = other }",
            '.apply { `package` = "com.example" }',
            ".putCharSequenceArrayListExtra(k, values)",
            ".putIntegerArrayListExtra(k, values)",
            ".apply { replaceExtras(bundle) }",
            ".apply { fillIn(other, 0) }",
            '.setAction("com.example.OTHER")',
            '.apply { action = "com.example.OTHER" }',
            ".apply { component = ComponentName(activity, cls) }",
            '.addCategory("android.intent.category.APP_EMAIL")',
            ".addCategory(Intent.CATEGORY_APP_MARKET)",
            ".apply { categories?.clear() }",
        )
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            for addition in additions:
                with self.subTest(adapter=adapter, addition=addition):
                    tampered = replace_once(real(adapter), anchor, f"{anchor}{addition}")
                    self.assert_finding({adapter: tampered}, adapter, "outbound-payload")

    def test_adapter_intents_start_only_from_their_reviewed_action(self) -> None:
        view = "Intent(Intent.ACTION_VIEW, "
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            for other in ('Intent("com.example.OTHER", ', "Intent(ComponentName(activity, cls), ",
                          "Intent.makeRestartActivityTask(cn).setData("):
                with self.subTest(adapter=adapter, other=other):
                    tampered = replace_once(real(adapter), view, other)
                    self.assert_finding({adapter: tampered}, adapter, "outbound-payload")
        for other in ('Intent("com.example.SEND")', "Intent(ComponentName(activity, cls))", "Intent()"):
            with self.subTest(adapter=DIAGNOSTICS, other=other):
                tampered = replace_once(real(DIAGNOSTICS), "Intent(Intent.ACTION_SEND)", other)
                self.assert_finding({DIAGNOSTICS: tampered}, DIAGNOSTICS, "outbound-payload")

    def test_the_browser_intent_carries_only_the_admitted_link(self) -> None:
        intent = "Intent(Intent.ACTION_VIEW, Uri.parse(accepted.link.uri.toString())"
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            for data in ("Intent(Intent.ACTION_VIEW, chosen", "Intent(Intent.ACTION_VIEW, accepted.link.uri.toAndroid()",
                         'Intent(Intent.ACTION_VIEW, Uri.fromFile(java.io.File("/data/x"))'):
                with self.subTest(adapter=adapter, data=data):
                    self.assert_finding({adapter: replace_once(real(adapter), intent, data)},
                                        adapter, "outbound-payload")

    def test_an_adapter_launches_only_the_intent_it_builds(self) -> None:
        additions = (
            "\nfun openAny(a: Activity, i: Intent) = a.startActivity(i)\n",
            "\nfun forward(i: Intent) = launch(i)\n",
            "\nprivate val relay: (Intent) -> Unit = { launch(it) }\n",
            "\nprivate val queue = mutableListOf<Intent>()\n",
            "\nfun incoming() = launch(activity.intent)\n",
        )
        for adapter in ADAPTERS:
            for addition in additions:
                with self.subTest(adapter=adapter, addition=addition):
                    self.assert_finding({adapter: real(adapter) + addition}, adapter, "intent-pass-through")
            with self.subTest(adapter=adapter, change="a second launcher"):
                self.assert_finding({adapter: real(adapter) + "\nfun go(c: Context) = activity.startActivity(null)\n"},
                                    adapter, "component-launch")
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            with self.subTest(adapter=adapter, change="launch another value"):
                self.assert_finding({adapter: replace_once(real(adapter), "launch(intent)", "launch(chosen)")},
                                    adapter, "intent-pass-through")
        with self.subTest(adapter=DIAGNOSTICS, change="send without the chooser"):
            self.assert_finding({DIAGNOSTICS: replace_once(
                real(DIAGNOSTICS), "launch(Intent.createChooser(send, activity.getString(R.string.diagnostics_chooser)))",
                "launch(send)")}, DIAGNOSTICS, "intent-pass-through")

    def test_an_adapter_launches_no_intent_it_was_handed(self) -> None:
        # The launched Intent's origin is checked, not how its type is spelled.
        browser = (
            "\nfun go(x: Any) { val intent = x as Intent; launch(intent) }\n",
            "\nfun go(x: Any) { val intent = x as? Intent ?: return; launch(intent) }\n",
            "\nfun go(x: Any) { if (x is android.content.Intent) launch(x) }\n",
            "\nfun go(x: android.content.Intent) { val intent = x; launch(intent) }\n",
            "\nprivate var pending: android.content.Intent? = null\n"
            "fun go() { val intent = pending ?: return; launch(intent) }\n",
            "\nfun <T> go(x: T) { val intent = x; launch(intent) }\n",
            "\nfun go(x: android.os.Parcelable) { val intent = x; launch(intent) }\n",
            "\nfun go(intent: Any) = launch(intent)\n",
            "\nfun bounce() = activity.run { launch(intent) }\n",
            "\nfun bounce() { with(activity) { launch(intent) } }\n",
            "\nfun bounce() = activity.apply { launch(intent) }\n",
            "\nfun bounce() = activity.let { launch(it.intent) }\n",
        )
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            for addition in browser:
                with self.subTest(adapter=adapter, addition=addition):
                    self.assert_finding({adapter: real(adapter) + addition}, adapter, "intent-pass-through")
        share = (
            "\nfun go(x: Any) { val send = x as Intent; launch(Intent.createChooser(send, null)) }\n",
            "\nfun go(x: android.content.Intent) { val send = x; launch(Intent.createChooser(send, null)) }\n",
            "\nfun go(send: Any) = launch(Intent.createChooser(send, null))\n",
        )
        for addition in share:
            with self.subTest(adapter=DIAGNOSTICS, addition=addition):
                self.assert_finding({DIAGNOSTICS: real(DIAGNOSTICS) + addition}, DIAGNOSTICS, "intent-pass-through")

    def test_a_launch_reads_only_the_declaration_in_its_own_block(self) -> None:
        # A second `launch(intent)` outside the reviewed declaration's block resolves to
        # something else (the Activity's own `intent` in a receiver scope), even with no
        # scope function named on the line.
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            with self.subTest(adapter=adapter):
                self.assert_finding({adapter: real(adapter) + "\nfun bounce() { launch(intent) }\n"},
                                    adapter, "intent-pass-through")
        with self.subTest(adapter=DIAGNOSTICS):
            self.assert_finding({DIAGNOSTICS: real(DIAGNOSTICS) +
                                 "\nfun bounce() { launch(Intent.createChooser(send, null)) }\n"},
                                DIAGNOSTICS, "intent-pass-through")

    def test_a_class_level_declaration_does_not_count(self) -> None:
        # A class-level `val` is visible in every member, where a receiver scope spelled
        # any way would make a bare `intent` the Activity's own incoming Intent.
        def at_class_end(text: str, addition: str) -> str:
            end = text.rstrip().rfind("}")
            return text[:end] + addition + text[end:]
        view = "\n    private val intent = Intent(Intent.ACTION_VIEW, Uri.parse(accepted.link.uri.toString()))\n"
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            for read in ("    private fun bounce(screen: Activity) { screen.run { launch(intent) } }\n",
                         "    private val bounce = { screen: Activity -> with(screen) { launch(intent) } }\n",
                         "    private fun Activity.bounce() { launch(intent) }\n"):
                with self.subTest(adapter=adapter, read=read):
                    self.assert_finding({adapter: at_class_end(real(adapter), view + read)},
                                        adapter, "intent-pass-through")
        with self.subTest(adapter=DIAGNOSTICS):
            self.assert_finding({DIAGNOSTICS: at_class_end(
                real(DIAGNOSTICS), "\n    private val send = Intent(Intent.ACTION_SEND)\n"
                "    private fun bounce(s: Activity) { s.run { launch(Intent.createChooser(send, null)) } }\n")},
                DIAGNOSTICS, "intent-pass-through")

    def test_an_adapter_may_not_rename_a_platform_class(self) -> None:
        self.assert_finding({HELP: replace_once(real(HELP), "import android.net.Uri\n", "import android.net.Uri as U\n")},
                            HELP, "import-alias")
        self.assert_finding({DIAGNOSTICS: real(DIAGNOSTICS) + "\ntypealias Send = android.content.Intent\n"},
                            DIAGNOSTICS, "import-alias")

    def test_browser_adapters_keep_policy_and_browsable_category(self) -> None:
        for adapter in BROWSER_ADAPTERS_FOR_TEST:
            with self.subTest(adapter=adapter, change="no browsable category"):
                tampered = replace_once(real(adapter), "\n                .addCategory(Intent.CATEGORY_BROWSABLE)", "") \
                    if adapter == HELP else \
                    replace_once(real(adapter), "\n                    .addCategory(Intent.CATEGORY_BROWSABLE)", "")
                self.assert_finding({adapter: tampered}, adapter, "adapter-contract")
            with self.subTest(adapter=adapter, change="no candidate check"):
                tampered = real(adapter).replace("LinkDecision.Candidate", "Any")
                self.assert_finding({adapter: tampered}, adapter, "adapter-contract")
            with self.subTest(adapter=adapter, change="a second view intent"):
                tampered = real(adapter) + "\nprivate val again = Intent(Intent.ACTION_VIEW)\n"
                self.assert_finding({adapter: tampered}, adapter, "adapter-contract")

    def test_diagnostics_adapter_sends_plain_text_only(self) -> None:
        text = real(DIAGNOSTICS)
        cases = {
            "adapter-contract": (
                replace_once(text, 'type = "text/plain"', 'type = "*/*"'),
                replace_once(text, "Intent(Intent.ACTION_SEND)", "Intent(Intent.ACTION_VIEW)"),
                replace_once(text, "putExtra(Intent.EXTRA_TEXT, report.text)", "putExtra(\"t\", report.text)"),
                text + '\nprivate fun again() = Intent(Intent.ACTION_SEND).apply { type = "text/html" }\n',
                replace_once(text, 'type = "text/plain"', "type = report.mimeType"),
                replace_once(text, 'type = "text/plain"', "type = report.mimeType")
                + '\n// Sharesheet MIME type = "text/plain" for the reviewed report\n',
            ),
            "outbound-payload": (
                replace_once(text, "putExtra(Intent.EXTRA_TEXT, report.text)",
                             "putExtra(Intent.EXTRA_TEXT, report.text)\n                "
                             "putExtra(Intent.EXTRA_STREAM, uri)"),
                replace_once(text, "putExtra(Intent.EXTRA_TEXT, report.text)",
                             "putExtra(Intent.EXTRA_TEXT, report.text)\n                "
                             "putExtra(Intent.EXTRA_EMAIL, arrayOf(to))"),
                replace_once(text, 'type = "text/plain"',
                             'type = "text/plain"\n                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)'),
                replace_once(text, 'type = "text/plain"',
                             'type = "text/plain"\n                setPackage("com.example.mail")'),
                replace_once(text, "Intent(Intent.ACTION_SEND)", "Intent(Intent.ACTION_SENDTO)"),
                replace_once(text, 'type = "text/plain"',
                             'type = "text/plain"\n                addCategory(Intent.CATEGORY_BROWSABLE)'),
            ),
        }
        for rule, variants in cases.items():
            for variant in variants:
                with self.subTest(rule=rule, variant=variants.index(variant)):
                    self.assert_finding({DIAGNOSTICS: variant}, DIAGNOSTICS, rule)

    def test_a_comment_quoting_the_mime_type_is_not_code(self) -> None:
        text = real(DIAGNOSTICS) + '\n// Sharesheet MIME type = "text/plain" for the reviewed report\n'
        self.assert_clean({SCREEN: CLEAN, DIAGNOSTICS: text})

    def test_a_listed_adapter_that_is_gone_fails_closed(self) -> None:
        for adapter in ADAPTERS:
            with self.subTest(adapter=adapter):
                result = run(self.tree({SCREEN: CLEAN, adapter: None}))
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"{adapter}: missing-adapter", result.stderr)

    def test_comments_and_strings_are_ignored_but_template_code_is_not(self) -> None:
        prose = (f"{CLEAN}// never startActivity, WebView, PendingIntent or Uri.parse here\n"
                 "/* outer /* nested sendBroadcast */ CustomTabsIntent */\n"
                 "val a = \"Intent.parseUri(x, 0)\"\n"
                 "val b = \"\"\"registerReceiver(r, f)\n addJavascriptInterface \"\"\"\n")
        self.assert_clean({SCREEN: prose})
        self.assert_finding({SCREEN: f"{CLEAN}val d = \"${{activity.startActivity(i)}}\"\n"},
                            SCREEN, "component-launch")

    def test_ordinary_names_that_share_words_are_allowed(self) -> None:
        ok = (f"{CLEAN}val data = load()\nvar type = 1\nval uri = java.net.URI(\"https://a.test\")\n"
              "fun inspect(x: Int) = x\nval flags = 0\nclass PreviewComponentRoute\n"
              "val viewState = webViewLike()\nfun webViewLike() = 1\n"
              "val saved = state.getParcelable<SavedState>(\"k\")\n")
        self.assert_clean({SCREEN: ok, CORE: ok.replace("android.preview", "core.preview")})
        # Local declarations inside an adapter are not Intent payload either.
        locals_only = "\nprivate val data = 1\nprivate var type = 2\nprivate val flags = 3\n"
        self.assert_clean({SCREEN: CLEAN, HELP: real(HELP) + locals_only,
                           DIAGNOSTICS: real(DIAGNOSTICS) + locals_only.replace("type", "kind")})

    def test_findings_name_file_line_and_rule_but_never_echo_source(self) -> None:
        secret = "private-draft-text-42"
        result = run(self.tree({SCREEN: f"{CLEAN}val u = Uri.parse(\"https://a.test/?q=\" + {secret.replace('-', '_')})\n"}))
        self.assertEqual(result.returncode, 1)
        self.assertIn(f"{SCREEN}:4: uri-from-text", result.stderr)
        self.assertNotIn("private_draft_text_42", result.stdout + result.stderr)
        self.assertNotIn("Uri.parse", result.stdout + result.stderr)

    def test_test_source_sets_are_not_shipped_and_stay_unchecked(self) -> None:
        files = {SCREEN: CLEAN,
                 "core/src/test/kotlin/Probe.kt": "val p = PendingIntent.getActivity(c, 0, i, 0)\n",
                 "preview/src/androidTest/kotlin/Probe.kt": "activity.startActivity(Intent.parseUri(t, 0))\n",
                 "preview/src/testDebug/kotlin/Probe.kt": "val v = WebView(c)\n"}
        self.assert_clean(files)

    def test_unreadable_files_missing_roots_and_unscanned_code_fail_closed(self) -> None:
        root = self.tree({SCREEN: CLEAN})
        (root / f"{PREVIEW}/Bad.kt").write_bytes(b"\xff\xfe\x00 not utf-8")
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("unreadable-source", result.stderr)
        root = self.tree({CORE: CLEAN}, adapters=False)
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("missing-adapter", result.stderr)
        root = self.tree({SCREEN: CLEAN})
        for path in sorted((root / "core/src/main").rglob("*"), reverse=True):
            path.rmdir() if path.is_dir() else path.unlink()
        (root / "core/src/main").rmdir()
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("core/src/main: missing-source-root", result.stderr)
        result = run(self.tree({SCREEN: CLEAN, "data/src/main/kotlin/Adapter.kt": CLEAN}))
        self.assertEqual(result.returncode, 1)
        self.assertIn("data/src/main: unscanned-source-root", result.stderr)


BROWSER_ADAPTERS_FOR_TEST = (HELP, SOURCES)


if __name__ == "__main__":
    unittest.main()
