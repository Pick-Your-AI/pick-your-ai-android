"""Tests for scripts/check_certificate_validation.py (part of #89).

Stdlib unittest only. The file is named test_android_* so the existing CI step in
.github/workflows/core.yml (`python -m unittest discover -s scripts/tests -p
'test_android*.py'`) runs it with no workflow edit. Each rule is proven by running the
real script in a subprocess against a fixture tree in a TemporaryDirectory, or against
the real repository, so a rule only counts when the script actually fails.
"""

from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
CHECKER = REPO_ROOT / "scripts" / "check_certificate_validation.py"
CORE = "core/src/main/kotlin/ai/pickyour/core"
OUTSIDE = f"{CORE}/preview/Sample.kt"
# Unlike the network boundary guard, the transport package gets no allowance here.
INSIDE = f"{CORE}/network/Sample.kt"
PREVIEW = "preview/src/main/kotlin/ai/pickyour/android/preview/Sample.kt"
MANIFEST = "preview/src/main/AndroidManifest.xml"
NSC = "preview/src/main/res/xml/network_security_config.xml"
CLEAN = "package ai.pickyour.core.preview\n\nfun clean(): Int = 1\n"

# One violating line per rule, all made-up code that never runs.
CASES = {
    "custom-trust-manager": (
        "val t = object : X509TrustManager {",
        "class AcceptAll : X509ExtendedTrustManager()",
        "val managers = arrayOf<TrustManager>(trustAll)",
        "override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit",
        "override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit",
        "override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()",
        "val issuers = manager.acceptedIssuers",
        "import javax.net.ssl.X509TrustManager",
        "import javax.net.ssl.X509TrustManager as Lenient",
        "val f = InsecureTrustManagerFactory.INSTANCE",
        "val s = TrustAllStrategy.INSTANCE",
        "val s = TrustSelfSignedStrategy()",
    ),
    "hostname-verifier": (
        "connection.hostnameVerifier = HostnameVerifier { _, _ -> true }",
        "connection.hostnameVerifier = lenient",
        "connection.setHostnameVerifier(lenient)",
        "HttpsURLConnection.setDefaultHostnameVerifier(lenient)",
        "val v = HttpsURLConnection.getDefaultHostnameVerifier()",
        "val v = NoopHostnameVerifier.INSTANCE",
        "val v = SSLSocketFactory.ALLOW_ALL_HOSTNAME_VERIFIER",
        "val v = AllowAllHostnameVerifier()",
        "import javax.net.ssl.HostnameVerifier",
    ),
    "insecure-socket-factory": (
        "val f = SSLCertificateSocketFactory.getInsecure(0, null)",
        "val f = SSLCertificateSocketFactory::getInsecure",
        "factory.setTrustManagers(managers)",
        "val b = OkHttpClient.Builder().insecure",
    ),
    "process-tls-default": (
        "SSLContext.setDefault(context)",
        "SSLContext . setDefault(context)",
        "HttpsURLConnection.setDefaultSSLSocketFactory(factory)",
        "Security.insertProviderAt(provider, 1)",
        "Security.addProvider(provider)",
        "Security.removeProvider(name)",
        "Security.setProperty(key, value)",
    ),
    "tls-error-bypass": (
        "override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {",
        "handler: SslErrorHandler",
    ),
}

# The real transport's shape: a checking trust manager built by TrustManagerFactory over a
# KeyStore of anchors, an SSLContext from it, and a per-connection socket factory.
ALLOWED = """package ai.pickyour.core.network

import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory

fun factory(anchors: KeyStore): Any {
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(anchors) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
}
fun default(): Any = HttpsURLConnection.getDefaultSSLSocketFactory()
fun use(connection: HttpsURLConnection, sockets: javax.net.ssl.SSLSocketFactory) {
    connection.sslSocketFactory = sockets
    connection.instanceFollowRedirects = false
}
fun classify(error: Throwable): Int = if (error is SSLException) 1 else 2
val insecureCount = 0
class TrustManagerFactoryUser
"""

MANIFEST_OK = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:allowBackup="false"
        android:usesCleartextTraffic="false" />
</manifest>
"""

NSC_OK = """<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors>
            <certificates src="system" />
        </trust-anchors>
    </base-config>
    <domain-config cleartextTrafficPermitted="false">
        <domain includeSubdomains="true">example.invalid</domain>
        <pin-set expiration="2027-01-01">
            <pin digest="SHA-256">AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=</pin>
        </pin-set>
        <trust-anchors>
            <certificates src="@raw/pinned_anchor" overridePins="false" />
        </trust-anchors>
    </domain-config>
</network-security-config>
"""


def run(root: Path) -> subprocess.CompletedProcess[str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith("PYTHON")}
    return subprocess.run([sys.executable, "-I", str(CHECKER), "--root", str(root)],
                          capture_output=True, text=True, timeout=60, env=env, check=False)


class CertificateValidationTest(unittest.TestCase):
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

    def test_real_repository_is_clean_and_its_transport_is_checked(self) -> None:
        client = REPO_ROOT / CORE / "network" / "PolicyHttpsClient.kt"
        self.assertTrue(client.is_file(), "the reviewed transport moved; update this test")
        result = run(REPO_ROOT)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("core/network included", result.stdout)
        self.assertIn("network security config", result.stdout)

    def test_real_transport_would_fail_if_it_built_a_lenient_trust_manager(self) -> None:
        # Copy the real client into a fixture and add one bypass line: the guard must see it
        # inside core/network, where the network boundary guard allows everything.
        client = (REPO_ROOT / CORE / "network" / "PolicyHttpsClient.kt").read_text(encoding="utf-8")
        self.assertEqual(run(self.tree({INSIDE: client})).returncode, 0)
        tampered = client + "\nprivate val lenient = HostnameVerifier { _, _ -> true }\n"
        self.assert_finding({INSIDE: tampered}, INSIDE, "hostname-verifier")

    def test_every_rule_rejects_each_bypass_inside_and_outside_core_network(self) -> None:
        for rule, lines in CASES.items():
            for line in lines:
                for where in (INSIDE, OUTSIDE):
                    with self.subTest(rule=rule, line=line, where=where):
                        self.assert_finding({where: f"{CLEAN}\nfun f() {{\n    {line}\n}}\n"},
                                            where, rule)

    def test_preview_java_and_kts_sources_are_checked_too(self) -> None:
        self.assert_finding({OUTSIDE: CLEAN, PREVIEW: "import javax.net.ssl.HostnameVerifier\n"},
                            PREVIEW, "hostname-verifier")
        for name in ("Sample.java", "sample.kts"):
            with self.subTest(name=name):
                relative = f"{CORE}/network/{name}"
                self.assert_finding(
                    {OUTSIDE: CLEAN, relative: "class A implements javax.net.ssl.X509TrustManager {}\n"},
                    relative, "custom-trust-manager")

    def test_the_platform_checking_trust_path_is_allowed(self) -> None:
        result = run(self.tree({INSIDE: ALLOWED, OUTSIDE: CLEAN}))
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_comments_and_strings_are_ignored_but_template_code_is_not(self) -> None:
        prose = (f"{CLEAN}// a trust-all X509TrustManager or HostnameVerifier is never allowed\n"
                 "/* outer /* nested checkServerTrusted */ getInsecure */\n"
                 "val a = \"onReceivedSslError\"\n"
                 "val b = \"\"\"SSLContext.setDefault(x)\n TrustAllStrategy \"\"\"\n")
        self.assertEqual(run(self.tree({INSIDE: prose})).returncode, 0)
        self.assert_finding({INSIDE: f"{CLEAN}val d = \"${{conn.hostnameVerifier}}\"\n"},
                            INSIDE, "hostname-verifier")

    def test_findings_name_file_line_and_rule_but_never_echo_source(self) -> None:
        secret = "private-draft-text-42"
        result = run(self.tree({INSIDE: f"{CLEAN}val v = HostnameVerifier {{ h, _ -> h == \"{secret}\" }}\n"}))
        self.assertEqual(result.returncode, 1)
        self.assertIn(f"{INSIDE}:4: hostname-verifier", result.stderr)
        self.assertNotIn(secret, result.stdout + result.stderr)
        self.assertNotIn("HostnameVerifier {", result.stdout + result.stderr)

    def test_manifest_cleartext_must_stay_false(self) -> None:
        self.assertEqual(run(self.tree({OUTSIDE: CLEAN, MANIFEST: MANIFEST_OK})).returncode, 0)
        absent = MANIFEST_OK.replace('\n        android:usesCleartextTraffic="false"', "")
        self.assertEqual(run(self.tree({OUTSIDE: CLEAN, MANIFEST: absent})).returncode, 0)
        for value in ("true", "@bool/cleartext", "TRUE", ""):
            with self.subTest(value=value):
                bad = MANIFEST_OK.replace('usesCleartextTraffic="false"', f'usesCleartextTraffic="{value}"')
                result = run(self.tree({OUTSIDE: CLEAN, MANIFEST: bad}))
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn(f"{MANIFEST}:3: manifest-cleartext", result.stderr)

    def test_manifests_in_other_modules_and_build_types_are_checked(self) -> None:
        bad = MANIFEST_OK.replace('"false" />', '"true" />')
        for relative in ("preview/src/debug/AndroidManifest.xml", "data/src/main/AndroidManifest.xml",
                         "config/src/release/AndroidManifest.xml"):
            with self.subTest(relative=relative):
                self.assert_finding({OUTSIDE: CLEAN, relative: bad}, relative, "manifest-cleartext")

    def test_a_safe_network_security_config_is_allowed(self) -> None:
        result = run(self.tree({OUTSIDE: CLEAN, NSC: NSC_OK}))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("1 network security config(s)", result.stdout)

    def test_network_security_config_bypasses_are_rejected(self) -> None:
        cases = {
            "nsc-cleartext": NSC_OK.replace('<base-config cleartextTrafficPermitted="false">',
                                            '<base-config cleartextTrafficPermitted="true">'),
            "nsc-user-ca": NSC_OK.replace('<certificates src="system" />',
                                          '<certificates src="user" />'),
            "nsc-override-pins": NSC_OK.replace('overridePins="false"', 'overridePins="true"'),
            "nsc-debug-overrides": NSC_OK.replace(
                "</network-security-config>",
                "    <debug-overrides>\n        <trust-anchors>\n"
                "            <certificates src=\"system\" />\n        </trust-anchors>\n"
                "    </debug-overrides>\n</network-security-config>"),
        }
        for rule, text in cases.items():
            with self.subTest(rule=rule):
                self.assert_finding({OUTSIDE: CLEAN, NSC: text}, NSC, rule)
        domain = NSC_OK.replace('<domain-config cleartextTrafficPermitted="false">',
                                '<domain-config cleartextTrafficPermitted="@bool/x">')
        self.assert_finding({OUTSIDE: CLEAN, NSC: domain}, NSC, "nsc-cleartext")

    def test_xml_findings_name_the_violating_occurrence_not_the_first(self) -> None:
        # The first occurrences are safe; only the later ones break a rule.
        nsc = NSC_OK.replace(
            "</network-security-config>",
            '    <domain-config\n        cleartextTrafficPermitted="true">\n'
            "        <domain>other.invalid</domain>\n"
            '        <trust-anchors><certificates overridePins="false" src="@raw/a" />\n'
            '            <certificates\n                src="user" overridePins="true" />\n'
            "        </trust-anchors>\n    </domain-config>\n</network-security-config>")
        result = run(self.tree({OUTSIDE: CLEAN, NSC: nsc}))
        self.assertEqual(result.returncode, 1, result.stdout)
        lines = nsc.split("\n")
        cleartext = next(i for i, l in enumerate(lines, 1) if 'cleartextTrafficPermitted="true"' in l)
        user = next(i for i, l in enumerate(lines, 1) if 'src="user"' in l)
        self.assertEqual(cleartext, 18)
        self.assertIn(f"{NSC}:{cleartext}: nsc-cleartext", result.stderr)
        self.assertIn(f"{NSC}:{user}: nsc-user-ca", result.stderr)
        self.assertIn(f"{NSC}:{user}: nsc-override-pins", result.stderr)
        manifest = MANIFEST_OK.replace(
            "</manifest>",
            '    <activity android:name=".A"\n        android:usesCleartextTraffic="true" />\n</manifest>')
        result = run(self.tree({OUTSIDE: CLEAN, MANIFEST: manifest}))
        self.assertEqual(result.returncode, 1, result.stdout)
        later = next(i for i, l in enumerate(manifest.split("\n"), 1) if 'usesCleartextTraffic="true"' in l)
        self.assertEqual(later, 5)
        self.assertIn(f"{MANIFEST}:{later}: manifest-cleartext", result.stderr)
        self.assertNotIn(f"{MANIFEST}:3:", result.stderr)

    def test_a_network_security_config_is_found_by_its_root_not_its_name(self) -> None:
        bad = NSC_OK.replace('src="system"', 'src="user"')
        relative = "preview/src/debug/res/xml/anything.xml"
        self.assert_finding({OUTSIDE: CLEAN, relative: bad}, relative, "nsc-user-ca")

    def test_test_source_sets_are_not_shipped_and_stay_unchecked(self) -> None:
        bad_nsc = NSC_OK.replace('src="system"', 'src="user"')
        files = {OUTSIDE: CLEAN,
                 "core/src/test/kotlin/Probe.kt": "val v = HostnameVerifier { _, _ -> true }\n",
                 "preview/src/androidTest/res/xml/nsc.xml": bad_nsc,
                 "preview/src/testDebug/kotlin/Probe.kt": "object : X509TrustManager {}\n"}
        result = run(self.tree(files))
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_other_resources_parse_and_pass(self) -> None:
        files = {OUTSIDE: CLEAN,
                 "config/src/main/res/values/colors.xml": "<resources><color name=\"a\">#fff</color></resources>\n",
                 "preview/src/main/res/xml/backup_rules.xml": "<data-extraction-rules/>\n"}
        self.assertEqual(run(self.tree(files)).returncode, 0)

    def test_unreadable_or_malformed_files_fail_closed(self) -> None:
        root = self.tree({OUTSIDE: CLEAN, NSC: "<network-security-config><base-config>\n"})
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn(f"{NSC}: unreadable-xml", result.stderr)
        root = self.tree({OUTSIDE: CLEAN, INSIDE: CLEAN})
        (root / f"{CORE}/network/Bad.kt").write_bytes(b"\xff\xfe\x00 not utf-8")
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("unreadable-source", result.stderr)

    def test_missing_roots_unscanned_code_and_empty_trees_fail_closed(self) -> None:
        self.assertEqual(run(self.tree({})).returncode, 1)
        root = self.tree({OUTSIDE: CLEAN})
        (root / "preview/src/main").rmdir()
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("preview/src/main: missing-source-root", result.stderr)
        result = run(self.tree({OUTSIDE: CLEAN, "data/src/main/kotlin/Adapter.kt": CLEAN}))
        self.assertEqual(result.returncode, 1)
        self.assertIn("data/src/main: unscanned-source-root", result.stderr)


if __name__ == "__main__":
    unittest.main()
