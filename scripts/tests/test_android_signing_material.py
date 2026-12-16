"""Signing-material and APK-configuration guard (part of #57).

Runs in CI through the existing `test_android*.py` discovery step, so the real-tree
case below fails the build as soon as a keystore, a literal signing password or a
secret-named BuildConfig/resource/manifest value lands in the repository.
"""

import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("signing_material", ROOT / "scripts/check_signing_material.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def gradle_rules(text):
    return [rule for _, rule in check.scan_gradle(text)]


def property_rules(text):
    return [rule for _, rule in check.scan_properties(text)]


def manifest_rules(text):
    return [rule for _, rule in check.scan_manifest(text)]


class GradleRulesTest(unittest.TestCase):
    def test_literal_signing_values_are_rejected(self):
        cases = [
            'storePassword = "hunter2"',
            "keyPassword = 'hunter2'",
            'keyAlias = "release"',
            'storeFile = file("release.jks")',
            'storeFile = rootProject.file("keys/upload.keystore")',
            'storeFile file("release.jks")',
            "storePassword 'hunter2'",
            'storePassword("hunter2")',
            'signingConfigs { create("release") { storePassword = "x"; keyAlias = "y" } }',
            'storeFile = file("""release.jks""")',
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertIn("literal-signing-value", gradle_rules(source))

    def test_injected_signing_properties_are_rejected(self):
        for source in [
            'extra["android.injected.signing.store.password"] = "x"',
            'val p = providers.gradleProperty("android.injected.signing.key.alias")',
        ]:
            with self.subTest(source=source):
                self.assertIn("injected-signing-property", gradle_rules(source))

    def test_secret_named_build_config_resource_and_placeholders_are_rejected(self):
        cases = [
            'buildConfigField("String", "API_KEY", "\\"abc\\"")',
            'buildConfigField "String", "CLIENT_SECRET", "\\"abc\\""',
            "buildConfigField('String', 'AUTH_TOKEN', '\"abc\"')",
            'buildConfigField("String", "SERVICE_PASSWORD", "\\"abc\\"")',
            'resValue("string", "maps_api_key", "abc")',
            'resValue "string", "upload_credential", "abc"',
            'buildConfigField("String", "SIGNING_KEY_ID", "\\"abc\\"")',
            'buildConfigField("String", "PRIVATE_KEY", "\\"abc\\"")',
            'manifestPlaceholders["MAPS_API_KEY"] = "abc"',
            'manifestPlaceholders += mapOf("sentryAuthToken" to "abc")',
            'manifestPlaceholders.put("accessKey", "abc")',
            "manifestPlaceholders = [apiKey: 'abc']",
            'manifestPlaceholders = ["clientSecret": "abc"]',
            'manifestPlaceholders += mapOf(\n    "host" to "example.invalid",\n    "API_TOKEN" to "abc",\n)',
            'buildConfigField("String", "OPENAI_KEY", "\\"abc\\"")',
            'buildConfigField("String", "openaiKey", "\\"abc\\"")',
            'resValue("string", "openai.key", "abc")',
            'buildConfigField("String", "GITHUB_TOKENS", "\\"abc\\"")',
            'resValue("string", "bearer", "abc")',
            'manifestPlaceholders["ANTHROPIC_KEY"] = "abc"',
            # camelCase with more after Token counts as GITHUB_TOKEN_VALUE does.
            'buildConfigField("String", "githubTokenValue", "\\"abc\\"")',
            'resValue("string", "authTokenProd", "abc")',
            'manifestPlaceholders["sentryTokenString"] = "abc"',
            # A bare plural can't be told apart from GITHUB_TOKENS, so it fails closed.
            'buildConfigField("int", "MAX_TOKENS", "4096")',
            'resValue("integer", "maxTokens", "4096")',
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertIn("secret-build-config", gradle_rules(source))

    def test_findings_point_at_the_secret_line(self):
        source = 'android {\n  manifestPlaceholders += mapOf(\n    "host" to "x",\n    "API_TOKEN" to "y",\n  )\n}'
        self.assertEqual([(4, "secret-build-config")], check.scan_gradle(source))

    def test_environment_reads_comments_and_ordinary_config_are_allowed(self):
        allowed = [
            'buildConfigField("String", "PYAI_ENVIRONMENT", "\\"preview\\"")',
            'buildTypes.getByName("debug") { signingConfig = null }',
            'storePassword = System.getenv("PYAI_STORE_PASSWORD")',
            'keyPassword = providers.environmentVariable("PYAI_KEY_PASSWORD").get()',
            'keyAlias = System.getenv("PYAI_KEY_ALIAS")',
            'storeFile = file(System.getenv("PYAI_STORE_FILE"))',
            '// storePassword = "example only"',
            '/* keyPassword = "x" /* nested */ still a comment */ val y = 1',
            'val text = "// storePassword = not a comment, but no assignment either"',
            'resValue("string", "workload_input_tokens_label", "Input")',
            'resValue("integer", "max_token_count", "4096")',
            'resValue("string", "tokenizer_name", "synthetic")',
            'resValue("integer", "maxTokenCount", "4096")',
            'resValue("integer", "maxTokensLimit", "4096")',
            'resValue("integer", "MAX_TOKENS_LIMIT", "4096")',
            'resValue("integer", "tokenBudget", "4096")',
            'resValue("string", "outputTokensLabel", "Output")',
            'resValue("string", "TokenizerName", "synthetic")',
            'resValue("string", "keyAlias", "Alias")',
            'resValue("string", "monkey", "banana")',
            'buildConfigField("String", "SORT_KEY_ORDER", "\\"asc\\"")',
            "manifestPlaceholders = [host: 'my-secret-host.invalid']",
            'manifestPlaceholders = [host: "a", path: "token-free"]',
            'manifestPlaceholders["appHost"] = "my-token-free-host.invalid"',
            'manifestPlaceholders += mapOf("host" to "secret-sounding-value.invalid")',
            'val passwordPolicy = "documented elsewhere"',
            'tasks.register("printSigningReport")',
        ]
        for source in allowed:
            with self.subTest(source=source):
                self.assertEqual([], gradle_rules(source))

    def test_token_resource_names_are_rejected_only_for_build_config_entries(self):
        self.assertEqual(["secret-build-config"],
                         gradle_rules('resValue("string", "github_token", "abc")'))


class PropertiesAndManifestRulesTest(unittest.TestCase):
    def test_secret_and_signing_properties_are_rejected(self):
        cases = {
            "storePassword=hunter2": "secret-property",
            "RELEASE_STORE_FILE=release.jks": "secret-property",
            "upload.key.alias = upload": "secret-property",
            "keyPassword: hunter2": "secret-property",
            "MAPS_API_KEY=abc": "secret-property",
            "sentry.auth.token=abc": "secret-property",
            "android.injected.signing.store.password=x": "injected-signing-property",
        }
        for source, rule in cases.items():
            with self.subTest(source=source):
                self.assertEqual([rule], property_rules(source))

    def test_ordinary_and_commented_properties_are_allowed(self):
        text = "\n".join([
            "org.gradle.jvmargs=-Xmx1g -Dfile.encoding=UTF-8",
            "android.useAndroidX=true",
            "kotlin.code.style=official",
            "# storePassword=hunter2",
            "! keyAlias=upload",
            "distributionSha256Sum=abc",
            "",
        ])
        self.assertEqual([], property_rules(text))

    def test_manifest_meta_data_with_secret_names_is_rejected(self):
        source = ('<manifest>\n<application>\n'
                  '<meta-data android:name="com.google.android.geo.API_KEY" android:value="abc"/>\n'
                  '<meta-data\n    android:value="x"\n    android:name="io.sentry.auth-token" />\n'
                  '</application>\n</manifest>')
        self.assertEqual([(3, "secret-manifest-meta-data"), (4, "secret-manifest-meta-data")],
                         check.scan_manifest(source))

    def test_ordinary_and_commented_manifest_meta_data_is_allowed(self):
        source = ('<manifest>\n<!-- <meta-data android:name="API_KEY" android:value="x"/> -->\n'
                  '<meta-data android:name="android.app.lib_name" android:value="preview"/>\n</manifest>')
        self.assertEqual([], manifest_rules(source))


class TreeTest(unittest.TestCase):
    def write(self, root, relative, data):
        path = root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(data, bytes):
            path.write_bytes(data)
        else:
            path.write_text(data, encoding="utf-8")

    def run_scan(self, root):
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr), contextlib.redirect_stdout(io.StringIO()):
            code = check.main(["--root", str(root)])
        return code, stderr.getvalue()

    def test_key_files_by_name_or_magic_are_rejected_without_echoing_values(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.write(root, "build.gradle.kts", 'plugins { }\n')
            self.write(root, "preview/release.jks", b"not really a keystore")
            self.write(root, "keys/UPLOAD.P12", b"x")
            self.write(root, "android/key.properties", "storePassword=hunter2\n")
            self.write(root, "docs/renamed.bin", b"\xfe\xed\xfe\xed\x00\x00\x00\x02")
            self.write(root, "docs/renamed2.dat", b"\xce\xce\xce\xce\x00\x00\x00\x02")
            self.write(root, "preview/build.gradle.kts", 'android { signingConfigs { create("r") { storePassword = "hunter2" } } }\n')
            self.write(root, "gradle.properties", "MAPS_API_KEY=abc123\n")
            self.write(root, "preview/src/main/AndroidManifest.xml",
                       '<manifest><meta-data android:name="API_KEY" android:value="abc123"/></manifest>')
            self.write(root, "preview/src/test/AndroidManifest.xml",
                       '<manifest><meta-data android:name="API_KEY" android:value="abc123"/></manifest>')
            self.write(root, "preview/src/androidTestDebug/AndroidManifest.xml",
                       '<manifest><meta-data android:name="API_KEY" android:value="abc123"/></manifest>')
            self.write(root, "preview/src/release/AndroidManifest.xml",
                       '<manifest><meta-data android:name="OPENAI_KEY" android:value="abc123"/></manifest>')
            self.write(root, "preview/src/staging/AndroidManifest.xml",
                       '<manifest>\n<meta-data android:name="sentry.bearer" android:value="abc123"/></manifest>')
            self.write(root, "build/outputs/debug.keystore", b"ignored build output")
            code, output = self.run_scan(root)
        self.assertEqual(1, code)
        for expected in [
            "preview/release.jks: key-material-file",
            "keys/UPLOAD.P12: key-material-file",
            "android/key.properties: key-material-file",
            "docs/renamed.bin: key-material-file",
            "docs/renamed2.dat: key-material-file",
            "preview/build.gradle.kts:1: literal-signing-value",
            "gradle.properties:1: secret-property",
            "preview/src/main/AndroidManifest.xml:1: secret-manifest-meta-data",
            "preview/src/release/AndroidManifest.xml:1: secret-manifest-meta-data",
            "preview/src/staging/AndroidManifest.xml:2: secret-manifest-meta-data",
        ]:
            self.assertIn(expected, output)
        self.assertNotIn("preview/src/test/AndroidManifest.xml", output)
        self.assertNotIn("preview/src/androidTestDebug/AndroidManifest.xml", output)
        self.assertNotIn("build/outputs", output)
        self.assertNotIn("hunter2", output)
        self.assertNotIn("abc123", output)

    def test_clean_tree_passes_and_empty_tree_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.assertEqual(1, self.run_scan(root)[0])
            self.write(root, "preview/build.gradle.kts",
                       'android { defaultConfig { buildConfigField("String", "PYAI_ENVIRONMENT", "\\"preview\\"") } }\n')
            self.write(root, "gradle.properties", "android.useAndroidX=true\n")
            self.assertEqual((0, ""), self.run_scan(root))

    def test_real_repository_has_no_signing_material_or_secret_configuration(self):
        count, problems = check.scan(ROOT)
        self.assertGreater(count, 0)
        self.assertEqual([], problems)


if __name__ == "__main__":
    unittest.main()
