"""Tests for scripts/check_network_boundary.py (part of #58).

Stdlib unittest only. The file is named test_android_* so the existing CI step in
.github/workflows/core.yml (`python -m unittest discover -s scripts/tests -p
'test_android*.py'`) runs it with no workflow edit. Each rule is proven by running the
real script in a subprocess against a fixture tree in a TemporaryDirectory, or against
the real repository, so a rule only counts when the script actually fails.
"""

from __future__ import annotations

import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
CHECKER = REPO_ROOT / "scripts" / "check_network_boundary.py"
CORE = "core/src/main/kotlin/ai/pickyour/core"
OUTSIDE = f"{CORE}/preview/Sample.kt"
INSIDE = f"{CORE}/network/Sample.kt"
PREVIEW = "preview/src/main/kotlin/ai/pickyour/android/preview/Sample.kt"
CLEAN = "package ai.pickyour.core.preview\n\nfun clean(): Int = 1\n"

# One violating line per rule, all made-up code that never runs.
CASES = {
    "url-connection": (
        "val c = java.net.URI(raw).toURL()",
        "val c = url.openConnection()",
        "val s = url.openStream()",
        "val open = URL::openConnection",
        "val c: HttpURLConnection? = null",
        "val c: HttpsURLConnection? = null",
        "val c: URLConnection? = null",
        "import java.net.URL",
        "import java . net . URL",
    ),
    "socket": (
        "val s = Socket(host, 443)",
        "val s = ServerSocket(0)",
        "val s = DatagramSocket()",
        "val f = SocketFactory.getDefault()",
        "val f = SSLCertificateSocketFactory.getDefault(1000)",
        "val f = SSLSocketFactory.getDefault()",
        "val c = SSLContext.getInstance(\"TLS\")",
        "val ch = SocketChannel.open()",
        "val ch = AsynchronousSocketChannel.open()",
        "val ch = DatagramChannel.open()",
    ),
    "dns-or-address": (
        "val a = InetAddress.getByName(host)",
        "val a = Inet6Address.getByName(host)",
        "val a = InetSocketAddress(host, 443)",
    ),
    "http-client-library": (
        "import okhttp3.OkHttpClient",
        "import com.squareup.okhttp.Request",
        "import retrofit2.Retrofit",
        "import io.ktor.client.HttpClient",
        "import com.android.volley.RequestQueue",
        "import org.apache.http.client.HttpClient",
        "import org.chromium.net.CronetEngine",
        "import io.grpc.ManagedChannel",
        "import java.net.http.HttpRequest",
        "import android.net.http.HttpResponseCache",
        "val client = HttpClient.newHttpClient()",
    ),
    "wildcard-network-import": (
        "import java.net.*",
        "import java . net . *",
        "import java.net.http.*",
        "import javax.net.*",
        "import javax.net.ssl.*",
        "import android.net.*",
        "import android.webkit.*",
    ),
    "webview-or-download": (
        "import android.webkit.WebViewClient",
        "val view = WebView(context)",
        "val manager = context.getSystemService(DownloadManager::class.java)",
    ),
    "process-network-default": (
        "CookieHandler.setDefault(handler)",
        "val cookies = CookieManager()",
        "ResponseCache.setDefault(cache)",
        "ProxySelector.setDefault(selector)",
        "import java.net.Authenticator",
        "Authenticator.setDefault(auth)",
        "URL.setURLStreamHandlerFactory(factory)",
        "HttpsURLConnection.setDefaultSSLSocketFactory(factory)",
        "x.setDefaultHostnameVerifier(verifier)",
    ),
}

# Code that maps or parses network data without opening anything stays allowed.
ALLOWED = """package ai.pickyour.core.analysis

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.channels.FileChannel
import android.net.Uri

fun map(error: Throwable): Int = when (error) {
    is SocketTimeoutException, is UnknownHostException -> 1
    is ConnectException, is NoRouteToHostException -> 2
    else -> 3
}
fun parse(raw: String): URI = URI(URLDecoder.decode(URLEncoder.encode(raw, "UTF-8"), "UTF-8"))
fun factory(): Any = object { fun createSocket(): Int = 0 }
class PolicyHttpsClientUser
"""


def run(root: Path) -> subprocess.CompletedProcess[str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith("PYTHON")}
    return subprocess.run([sys.executable, "-I", str(CHECKER), "--root", str(root)],
                          capture_output=True, text=True, timeout=60, env=env, check=False)


def load_script(name: str):
    spec = importlib.util.spec_from_file_location(name, REPO_ROOT / "scripts" / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class NetworkBoundaryTest(unittest.TestCase):
    def tree(self, files: dict[str, str]) -> Path:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        for configured in ("core/src/main", "preview/src/main"):
            (root / configured).mkdir(parents=True, exist_ok=True)
        for relative, text in files.items():
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        return root

    def assert_finding(self, files: dict[str, str], where: str, rule: str) -> None:
        result = run(self.tree(files))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(f"{where}:", result.stderr)
        self.assertIn(f": {rule}", result.stderr)

    def test_real_repository_is_clean_and_keeps_its_transport_inside_the_boundary(self) -> None:
        result = run(REPO_ROOT)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("outside core/network", result.stdout)
        client = REPO_ROOT / CORE / "network" / "PolicyHttpsClient.kt"
        self.assertTrue(client.is_file(), "the reviewed transport moved; update BOUNDARY")

    def test_every_rule_rejects_each_primitive_outside_the_boundary(self) -> None:
        for rule, lines in CASES.items():
            for line in lines:
                with self.subTest(rule=rule, line=line):
                    self.assert_finding({OUTSIDE: f"{CLEAN}\nfun f() {{\n    {line}\n}}\n"},
                                        OUTSIDE, rule)

    def test_preview_sources_are_checked_too(self) -> None:
        self.assert_finding({OUTSIDE: CLEAN, PREVIEW: "import android.webkit.WebView\n"},
                            PREVIEW, "webview-or-download")

    def test_java_sources_and_kotlin_scripts_are_checked(self) -> None:
        for name in ("Sample.java", "sample.kts"):
            with self.subTest(name=name):
                relative = f"{CORE}/preview/{name}"
                self.assert_finding({OUTSIDE: CLEAN, relative: "new java.net.Socket(host, 1);\n"},
                                    relative, "socket")

    def test_the_boundary_package_may_use_them(self) -> None:
        body = "\n".join(line for lines in CASES.values() for line in lines)
        result = run(self.tree({OUTSIDE: CLEAN, INSIDE: body}))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("1 files inside it not checked", result.stdout)

    def test_the_allowance_is_an_exact_directory_not_a_name_match(self) -> None:
        line = "val s = Socket(host, 443)\n"
        for relative in (f"{CORE}/network2/Sample.kt", f"{CORE}/networkSample.kt",
                         "preview/src/main/kotlin/ai/pickyour/android/preview/network/Sample.kt",
                         f"{CORE}/preview/network/Sample.kt"):
            with self.subTest(relative=relative):
                self.assert_finding({OUTSIDE: CLEAN, relative: line}, relative, "socket")

    def test_mapping_and_parsing_types_are_allowed(self) -> None:
        result = run(self.tree({OUTSIDE: ALLOWED}))
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_comments_and_strings_are_ignored_but_template_code_is_not(self) -> None:
        prose = (f"{CLEAN}// Socket(host) and url.openConnection() in a comment\n"
                 "/* outer /* nested WebView */ still a comment HttpURLConnection */\n"
                 "val a = \"InetAddress.getByName(host)\"\n"
                 "val b = \"\"\"okhttp3.OkHttpClient\n CookieHandler \"\"\"\n"
                 "val c = 'S'\n")
        result = run(self.tree({OUTSIDE: prose}))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assert_finding({OUTSIDE: f"{CLEAN}val d = \"${{url.openStream()}}\"\n"},
                            OUTSIDE, "url-connection")

    def test_backticked_kotlin_identifiers_do_not_hide_network_primitives(self) -> None:
        cases = (
            ("single-quote", 'val `don\'t` = java.net.Socket("evil.example", 443)\n', 4),
            ("double-quote", 'val `a"b` = java.net.Socket("evil.example", 443)\n', 4),
            ("triple-quote", 'val `bypass"""` = 0\nval s = java.net.Socket("evil.example", 443)\n', 5),
            ("block-comment", 'val `a/*b` = 0\nval s = java.net.Socket("evil.example", 443)\n', 5),
            ("line-comment", 'val `a//b` = java.net.Socket("evil.example", 443)\n', 4),
            ("two-backticks", 'val `don\'t` = `ok` + java.net.Socket("evil.example", 443)\n', 4),
            ("backticked-primitive", 'val s = java.net.`Socket`("evil.example", 443)\n', 4),
            ("template-open-brace", 'val x = "${`a{b`}"; val s = java.net.Socket("evil.example", 443)\n', 4),
            ("template-close-brace", 'val x = "${`a}b` + java.net.Socket("evil.example", 443)}"\n', 4),
            ("template-double-quote", 'fun g() { val x = "${`a"b`}" }; val s = java.net.Socket("evil.example", 443)\n', 4),
            ("raw-template-single-quote", 'val x = """${`don\'t`} ${java.net.Socket("evil.example", 443)}"""\n', 4),
            ("template-triple-quote", 'val x = "${`a"""b`}"\nval s = java.net.Socket("evil.example", 443)\n', 5),
            ("template-block-comment", 'val x = "${`a/*b`} ${java.net.Socket("evil.example", 443)}"\n', 4),
        )
        for label, snippet, line in cases:
            with self.subTest(case=label):
                result = run(self.tree({OUTSIDE: f"{CLEAN}{snippet}"}))
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn(f"{OUTSIDE}:{line}: socket", result.stderr)

    def test_unclosed_backtick_stops_at_newline(self) -> None:
        for label, snippet in (
            ("triple-quote", 'val a = `unclosed"""\nval s = java.net.Socket("evil.example", 443)\n'),
            ("block-comment", 'val a = `unclosed/*\nval s = java.net.Socket("evil.example", 443)\n'),
        ):
            with self.subTest(case=label):
                result = run(self.tree({OUTSIDE: f"{CLEAN}{snippet}"}))
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn(f"{OUTSIDE}:5: socket", result.stderr)

        for label, snippet in (
            ("comment-and-string", 'val a = `unclosed\n// Socket(host, 443)\nval b = "Socket(host, 443)"\n'),
            ("later-backtick", 'val a = `unclosed\nval `ok` = 1\n// Socket(host, 443)\n'),
        ):
            with self.subTest(case=label):
                result = run(self.tree({OUTSIDE: f"{CLEAN}{snippet}"}))
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_clean_backticks_and_java_backtick_literals_stay_allowed(self) -> None:
        kotlin = (
            f"{CLEAN}"
            "fun `don't log`(): Int = 1\n"
            'val `say "hi"` = 2\n'
            'val `triple"""name` = 3\n'
            "// `don't` Socket(host, 443)\n"
            'val prose = "`bypass\\"\\"\\"` Socket(host, 443)"\n'
            'val raw = """`a/*b` Socket(host, 443)"""\n'
            "val tick = '`'\n"
        )
        java_clean = (
            "class Clean {\n"
            "    char tick = '`'; // Socket(host, 443)\n"
            '    String doc = "`Socket`";\n'
            "}\n"
        )
        result = run(self.tree({OUTSIDE: kotlin, f"{CORE}/preview/Clean.java": java_clean}))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

        java_bad = f"{CORE}/preview/Bad.java"
        result = run(self.tree({
            OUTSIDE: CLEAN,
            java_bad: "char tick = '`';\nnew java.net.Socket(host, 443);\n",
        }))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(f"{java_bad}:2: socket", result.stderr)

    def test_strip_code_keeps_offsets_and_newlines_with_backticks(self) -> None:
        boundary = load_script("check_network_boundary")
        source = (
            'val `don\'t` = "${`a}b` + Socket(host, 443)}" // comment\n'
            'val `bypass"""` = /* block */ "Socket"\n'
            'val a = `unclosed\n'
            '// Socket(host, 443)\n'
        )
        stripped = boundary.strip_code(source)
        self.assertEqual(len(source), len(stripped))
        self.assertEqual(source.count("\n"), stripped.count("\n"))
        self.assertIn("Socket(host, 443)", stripped.splitlines()[0])
        self.assertNotIn("comment", stripped)
        self.assertNotIn("block", stripped)
        self.assertNotIn("Socket", stripped.splitlines()[1])
        self.assertNotIn("Socket", stripped.splitlines()[3])

    def test_shared_strip_code_protects_sibling_security_guards_from_backticks(self) -> None:
        certs = load_script("check_certificate_validation")
        storage = load_script("check_private_storage")
        navigation = load_script("check_outgoing_navigation")
        text_input = load_script("check_text_input_privacy")

        self.assertEqual(
            [(2, "custom-trust-manager")],
            certs.scan_text('val `bypass"""` = 0\nclass T : X509TrustManager {}\n'),
        )
        self.assertEqual(
            [(1, "hostname-verifier")],
            certs.scan_text("val `don't` = HostnameVerifier { _, _ -> true }\n"),
        )
        self.assertEqual(
            [(1, "world-accessible-mode")],
            storage.scan_text("val `don't` = Context.MODE_WORLD_READABLE\n"),
        )
        self.assertEqual(
            [(2, "shared-storage")],
            storage.scan_text('val `bypass"""` = 0\nval m = MediaStore.Downloads.EXTERNAL_CONTENT_URI\n'),
        )
        self.assertEqual(
            [(1, "pending-intent")],
            navigation.scan_source(OUTSIDE, "val `don't` = PendingIntent.getActivity(ctx, 0, i, 0)\n"),
        )
        self.assertEqual(
            [(2, "uri-from-text")],
            navigation.scan_source(OUTSIDE, 'val `bypass"""` = 0\nval u = Uri.parse(raw)\n'),
        )
        self.assertEqual(
            [(1, "clipboard")],
            text_input.scan_text('val `don\'t` = ClipData.newPlainText("a", "b")\n'),
        )
        self.assertEqual(
            [(2, "editor-unconfigured")],
            text_input.scan_text('val `bypass"""` = 0\nval e = EditText(ctx)\n'),
        )

    def test_findings_name_file_line_and_rule_but_never_echo_source(self) -> None:
        secret = "private-draft-text-42"
        result = run(self.tree({OUTSIDE: f"{CLEAN}val s = Socket(\"{secret}\", 443)\n"}))
        self.assertEqual(result.returncode, 1)
        self.assertIn(f"{OUTSIDE}:4: socket", result.stderr)
        self.assertNotIn(secret, result.stdout + result.stderr)
        self.assertNotIn("Socket(", result.stdout + result.stderr)

    def test_a_missing_configured_root_fails_closed(self) -> None:
        root = self.tree({OUTSIDE: CLEAN})
        (root / "preview/src/main").rmdir()
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("preview/src/main: missing-source-root", result.stderr)

    def test_another_module_with_code_must_be_scanned_but_resources_need_nothing(self) -> None:
        resources = {OUTSIDE: CLEAN, "config/src/main/res/values/look.xml": "<resources/>\n"}
        self.assertEqual(run(self.tree(resources)).returncode, 0)
        for relative in ("data/src/main/kotlin/ai/pickyour/data/Adapter.kt",
                         "app/src/main/java/ai/pickyour/app/Entry.java",
                         "preview/src/debug/kotlin/ai/pickyour/android/preview/Net.kt",
                         "core/src/release/kotlin/ai/pickyour/core/Net.kt"):
            with self.subTest(relative=relative):
                result = run(self.tree({OUTSIDE: CLEAN, relative: CLEAN}))
                self.assertEqual(result.returncode, 1)
                source_set = "/".join(relative.split("/")[:3])
                self.assertIn(f"{source_set}: unscanned-source-root", result.stderr)

    def test_test_source_sets_are_not_shipped_and_stay_unchecked(self) -> None:
        line = "val s = Socket(host, 443)\n"
        for relative in ("core/src/test/kotlin/Probe.kt", "preview/src/androidTest/kotlin/Probe.kt",
                         "preview/src/testDebug/kotlin/Probe.kt"):
            with self.subTest(relative=relative):
                self.assertEqual(run(self.tree({OUTSIDE: CLEAN, relative: line})).returncode, 0)

    def test_star_imports_of_other_packages_stay_allowed(self) -> None:
        body = (f"{CLEAN}import java.util.*\nimport java.nio.channels.*\n"
                "import android.content.*\nimport java.netcode.*\n")
        self.assertEqual(run(self.tree({OUTSIDE: body})).returncode, 0)

    def test_empty_or_unreadable_trees_fail_closed(self) -> None:
        self.assertEqual(run(self.tree({})).returncode, 1)
        only_inside = run(self.tree({INSIDE: "val s = Socket(host, 443)\n"}))
        self.assertEqual(only_inside.returncode, 1)
        root = self.tree({OUTSIDE: CLEAN})
        (root / f"{CORE}/preview/Bad.kt").write_bytes(b"\xff\xfe\x00 not utf-8")
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("unreadable-source", result.stderr)


if __name__ == "__main__":
    unittest.main()
