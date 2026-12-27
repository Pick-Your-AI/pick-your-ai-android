"""Tests for scripts/check_private_storage.py (part of #89).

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
CHECKER = REPO_ROOT / "scripts" / "check_private_storage.py"
CORE = "core/src/main/kotlin/ai/pickyour/core"
CORE_FILE = f"{CORE}/storage/Sample.kt"
PREVIEW = "preview/src/main/kotlin/ai/pickyour/android/preview/Sample.kt"
REAL_ACTIVITY = "preview/src/main/kotlin/ai/pickyour/android/preview/PreviewActivity.kt"
MANIFEST = "preview/src/main/AndroidManifest.xml"
BACKUP = "preview/src/main/res/xml/backup_rules.xml"
PATHS = "preview/src/main/res/xml/file_paths.xml"
CLEAN = "package ai.pickyour.core.storage\n\nfun clean(): Int = 1\n"

# One violating line per rule, all made-up code that never runs.
CASES = {
    "world-accessible-mode": (
        "val out = context.openFileOutput(name, Context.MODE_WORLD_READABLE)",
        "val out = openFileOutput(name, MODE_WORLD_WRITEABLE)",
        "val prefs = getSharedPreferences(name, Context.MODE_MULTI_PROCESS)",
        "import android.content.Context.MODE_WORLD_READABLE",
    ),
    "shared-storage": (
        "val dir = context.getExternalFilesDir(null)",
        "val dirs = context.getExternalFilesDirs(null)",
        "val dir = externalCacheDir",
        "val dirs = context.externalMediaDirs",
        "val dir = Environment.getExternalStorageDirectory()",
        "val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)",
        "val state = Environment.getExternalStorageState()",
        "val dir = context.obbDir",
        "val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI",
        "import android.provider.MediaStore",
        "val name = DIRECTORY_DOCUMENTS",
    ),
    "file-permission-change": (
        "file.setReadable(true, false)",
        "file.setWritable(true)",
        "file.setExecutable(true, false)",
        "Files.setPosixFilePermissions(path, perms)",
        "val perms = PosixFilePermissions.fromString(\"rw-r--r--\")",
        "Os.chmod(path, 420)",
        "Os.fchmod(fd, 448)",
    ),
    "file-uri-share": (
        "val uri = FileProvider.getUriForFile(context, authority, file)",
        "import androidx.core.content.FileProvider",
        "val uri = Uri.fromFile(file)",
        "val toUri = Uri::fromFile",
    ),
}

# Private storage the preview really uses, plus the Storage Access Framework and URIs
# that are not app files. None of it may be flagged.
ALLOWED = """package ai.pickyour.core.storage

import android.content.Context
import android.content.Intent
import android.net.Uri

fun private(context: Context) {
    val drafts = context.filesDir.toPath().resolve("drafts")
    val retained = context.noBackupFilesDir.toPath()
    val scratch = context.cacheDir
    val codeCache = context.codeCacheDir
    val out = context.openFileOutput("draft", Context.MODE_PRIVATE)
    val prefs = context.getSharedPreferences("p", Context.MODE_PRIVATE)
    val create = Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
    val open = Intent(Intent.ACTION_OPEN_DOCUMENT)
    val link = Uri.parse("https://example.invalid/")
    val path = drafts.toUri()
    val readable = drafts.toFile().canRead()
    val external = ExternalLinkPolicy(emptySet())
    val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION
}
"""

MANIFEST_OK = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:allowBackup="false"
        android:requestLegacyExternalStorage="false"
        android:dataExtractionRules="@xml/backup_rules" />
</manifest>
"""

BACKUP_OK = """<?xml version="1.0" encoding="utf-8"?>
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="root" path="." />
        <exclude domain="file" path="." />
    </cloud-backup>
    <device-transfer>
        <exclude domain="root" path="." />
    </device-transfer>
</data-extraction-rules>
"""

PATHS_OK = """<paths>
    <files-path name="exports" path="exports/" />
    <cache-path name="scratch" path="scratch/" />
</paths>
"""


def run(root: Path) -> subprocess.CompletedProcess[str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith("PYTHON")}
    return subprocess.run([sys.executable, "-I", str(CHECKER), "--root", str(root)],
                          capture_output=True, text=True, timeout=60, env=env, check=False)


def line_of(text: str, needle: str) -> int:
    return next(i for i, line in enumerate(text.split("\n"), 1) if needle in line)


class PrivateStorageTest(unittest.TestCase):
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

    def test_real_repository_is_clean_and_its_backup_rules_are_checked(self) -> None:
        result = run(REPO_ROOT)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("1 backup rule file(s) with no include", result.stdout)

    def test_real_activity_would_fail_if_it_wrote_to_shared_storage(self) -> None:
        text = (REPO_ROOT / REAL_ACTIVITY).read_text(encoding="utf-8")
        self.assertEqual(run(self.tree({CORE_FILE: CLEAN, REAL_ACTIVITY: text})).returncode, 0)
        bad = text + "\nprivate fun leak(context: android.content.Context) = context.getExternalFilesDir(null)\n"
        result = run(self.tree({CORE_FILE: CLEAN, REAL_ACTIVITY: bad}))
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn(f"{REAL_ACTIVITY}:{len(bad.split(chr(10))) - 1}: shared-storage", result.stderr)

    def test_every_rule_rejects_each_case_in_core_and_preview(self) -> None:
        for rule, lines in CASES.items():
            for line in lines:
                for where in (CORE_FILE, PREVIEW):
                    with self.subTest(rule=rule, line=line, where=where):
                        files = {CORE_FILE: CLEAN, PREVIEW: CLEAN}
                        files[where] = f"{CLEAN}{line}\n"
                        result = run(self.tree(files))
                        self.assertEqual(result.returncode, 1, result.stdout)
                        self.assertIn(f"{where}:4: {rule}", result.stderr)

    def test_java_and_kts_sources_are_checked_too(self) -> None:
        java = "preview/src/main/java/ai/pickyour/android/preview/Legacy.java"
        self.assert_finding({CORE_FILE: CLEAN, java: "class L { java.io.File d = getExternalCacheDir(); }\n"},
                            java, "shared-storage")
        kts = "core/src/main/kotlin/script.kts"
        self.assert_finding({CORE_FILE: CLEAN, kts: "val f = Uri.fromFile(file)\n"}, kts, "file-uri-share")

    def test_private_storage_and_the_storage_access_framework_are_allowed(self) -> None:
        result = run(self.tree({CORE_FILE: ALLOWED}))
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_comments_and_strings_are_ignored_but_template_code_is_not(self) -> None:
        prose = (f"{CLEAN}// never call getExternalFilesDir here\n"
                 "/* MODE_WORLD_READABLE /* nested */ is gone */\n"
                 "val note = \"FileProvider is not used\"\n"
                 "val raw = \"\"\"Uri.fromFile(file)\"\"\"\n")
        self.assertEqual(run(self.tree({CORE_FILE: prose})).returncode, 0)
        template = f"{CLEAN}val s = \"${{context.getExternalFilesDir(null)}}\"\n"
        self.assert_finding({CORE_FILE: template}, f"{CORE_FILE}:4", "shared-storage")

    def test_findings_name_file_line_and_rule_but_never_echo_source(self) -> None:
        secret = "private-draft-text-42"
        result = run(self.tree({CORE_FILE: f"{CLEAN}val f = java.io.File(\"{secret}\").setReadable(true, false)\n"}))
        self.assertEqual(result.returncode, 1)
        self.assertIn(f"{CORE_FILE}:4: file-permission-change", result.stderr)
        self.assertNotIn(secret, result.stdout + result.stderr)
        self.assertNotIn("setReadable", result.stdout + result.stderr)

    def test_manifest_storage_rules_name_the_violating_line(self) -> None:
        self.assertEqual(run(self.tree({CORE_FILE: CLEAN, MANIFEST: MANIFEST_OK})).returncode, 0)
        cases = {
            "manifest-legacy-storage": (MANIFEST_OK.replace(
                'requestLegacyExternalStorage="false"', 'requestLegacyExternalStorage="true"'),
                'requestLegacyExternalStorage="true"'),
            "manifest-backup": (MANIFEST_OK.replace('allowBackup="false"', 'allowBackup="@bool/backup"'),
                                'allowBackup="@bool/backup"'),
            "manifest-shared-user-id": (MANIFEST_OK.replace(
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:sharedUserId="ai.pickyour.shared">'), "sharedUserId"),
        }
        for permission in ("WRITE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
                           "READ_MEDIA_IMAGES", "ACCESS_MEDIA_LOCATION"):
            text = MANIFEST_OK.replace(
                "    <application",
                '    <uses-permission android:name="android.permission.INTERNET" />\n'
                f'    <uses-permission-sdk-23\n        android:name="android.permission.{permission}" />\n'
                "    <application")
            cases[f"manifest-storage-permission {permission}"] = (text, permission)
        preserve = MANIFEST_OK.replace('android:requestLegacyExternalStorage="false"',
                                       'android:preserveLegacyExternalStorage="true"')
        cases["manifest-legacy-storage preserve"] = (preserve, "preserveLegacyExternalStorage")
        for label, (text, needle) in cases.items():
            rule = label.split()[0]
            with self.subTest(label=label):
                result = run(self.tree({CORE_FILE: CLEAN, MANIFEST: text}))
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn(f"{MANIFEST}:{line_of(text, needle)}: {rule}", result.stderr)

    def test_a_main_manifest_must_turn_backup_off_itself(self) -> None:
        # The platform default for android:allowBackup is true, so leaving it out is not enough.
        omitted = MANIFEST_OK.replace('<application android:allowBackup="false"\n        ', "<application ")
        self.assertNotIn("allowBackup", omitted)
        for relative in (MANIFEST, "data/src/main/AndroidManifest.xml"):
            with self.subTest(relative=relative):
                self.assert_finding({CORE_FILE: CLEAN, relative: omitted}, f"{relative}:2", "manifest-backup")
        # A build-type overlay or a manifest with no <application> inherits the main manifest's value.
        overlay = {CORE_FILE: CLEAN, MANIFEST: MANIFEST_OK, "preview/src/debug/AndroidManifest.xml": omitted,
                   "config/src/main/AndroidManifest.xml":
                       '<manifest xmlns:android="http://schemas.android.com/apk/res/android" />\n'}
        self.assertEqual(run(self.tree(overlay)).returncode, 0)

    def test_a_permission_removed_by_the_manifest_merger_is_allowed(self) -> None:
        tools = 'xmlns:tools="http://schemas.android.com/tools"'
        base = MANIFEST_OK.replace('apk/res/android">', f'apk/res/android"\n    {tools}>')
        for node, fails in (("remove", False), ("removeAll", False), ("merge", True), ("replace", True)):
            text = base.replace("    <application",
                                '    <uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE"\n'
                                f'        tools:node="{node}" />\n    <application')
            with self.subTest(node=node):
                result = run(self.tree({CORE_FILE: CLEAN, MANIFEST: text}))
                self.assertEqual(result.returncode, 1 if fails else 0, result.stderr)
                if fails:
                    self.assertIn(f"{MANIFEST}:{line_of(text, 'WRITE_EXTERNAL_STORAGE')}: "
                                  "manifest-storage-permission", result.stderr)

    def test_manifests_in_other_modules_and_build_types_are_checked(self) -> None:
        bad = MANIFEST_OK.replace('allowBackup="false"', 'allowBackup="true"')
        for relative in ("preview/src/debug/AndroidManifest.xml", "data/src/main/AndroidManifest.xml",
                         "config/src/release/AndroidManifest.xml"):
            with self.subTest(relative=relative):
                self.assert_finding({CORE_FILE: CLEAN, relative: bad}, f"{relative}:2", "manifest-backup")

    def test_backup_rules_may_exclude_but_never_include(self) -> None:
        self.assertEqual(run(self.tree({CORE_FILE: CLEAN, BACKUP: BACKUP_OK})).returncode, 0)
        cloud = BACKUP_OK.replace('<exclude domain="file" path="." />',
                                  '<exclude domain="file" path="." />\n        <include domain="file" path="drafts/" />')
        self.assert_finding({CORE_FILE: CLEAN, BACKUP: cloud}, f"{BACKUP}:{line_of(cloud, '<include')}",
                            "backup-include")
        legacy = ('<?xml version="1.0" encoding="utf-8"?>\n<full-backup-content>\n'
                  '    <exclude domain="database" path="." />\n'
                  '    <include domain="sharedpref" path="." />\n</full-backup-content>\n')
        relative = "preview/src/debug/res/xml/legacy_backup.xml"
        self.assert_finding({CORE_FILE: CLEAN, relative: legacy}, f"{relative}:4", "backup-include")

    def test_every_backup_mode_must_exclude_something(self) -> None:
        # A present mode with no <exclude> backs up everything it can reach.
        empty = BACKUP_OK.replace('    <device-transfer>\n        <exclude domain="root" path="." />\n',
                                  "    <device-transfer>\n")
        self.assert_finding({CORE_FILE: CLEAN, BACKUP: empty}, f"{BACKUP}:{line_of(empty, '<device-transfer')}",
                            "backup-without-exclude")
        cross = BACKUP_OK.replace("</data-extraction-rules>",
                                  "    <cross-platform-transfer platform=\"ios\" />\n</data-extraction-rules>")
        self.assert_finding({CORE_FILE: CLEAN, BACKUP: cross},
                            f"{BACKUP}:{line_of(cross, '<cross-platform-transfer')}", "backup-without-exclude")
        relative = "preview/src/main/res/xml/legacy_backup.xml"
        self.assert_finding({CORE_FILE: CLEAN, relative: "<full-backup-content />\n"}, f"{relative}:1",
                            "backup-without-exclude")
        ok = "<full-backup-content>\n    <exclude domain=\"root\" path=\".\" />\n</full-backup-content>\n"
        self.assertEqual(run(self.tree({CORE_FILE: CLEAN, relative: ok})).returncode, 0)

    def test_sibling_or_indirect_excludes_cannot_satisfy_an_empty_backup_section(self) -> None:
        cases = {
            "self-closing device-transfer with sibling exclude": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup>\n'
                '        <exclude domain="root" path="." />\n'
                '    </cloud-backup>\n'
                '    <device-transfer />\n'
                '    <exclude domain="root" path="." />\n'
                '</data-extraction-rules>\n',
                "<device-transfer",
            ),
            "self-closing cloud-backup with attribute and sibling exclude": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup\n'
                '        disableIfNoEncryptionCapabilities="true" />\n'
                '    <exclude domain="root" path="." />\n'
                '    <device-transfer>\n'
                '        <exclude domain="root" path="." />\n'
                '    </device-transfer>\n'
                '</data-extraction-rules>\n',
                "<cloud-backup",
            ),
            "empty cloud-backup before valid device-transfer": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup></cloud-backup>\n'
                '    <device-transfer>\n'
                '        <exclude domain="root" path="." />\n'
                '    </device-transfer>\n'
                '</data-extraction-rules>\n',
                "<cloud-backup",
            ),
            "empty cloud-backup with sibling exclude before valid device-transfer": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup></cloud-backup>\n'
                '    <exclude domain="root" path="." />\n'
                '    <device-transfer>\n'
                '        <exclude domain="root" path="." />\n'
                '    </device-transfer>\n'
                '</data-extraction-rules>\n',
                "<cloud-backup",
            ),
            "empty device-transfer with wrapped sibling exclude": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup>\n'
                '        <exclude domain="root" path="." />\n'
                '    </cloud-backup>\n'
                '    <device-transfer></device-transfer>\n'
                '    <other><exclude domain="root" path="." /></other>\n'
                '</data-extraction-rules>\n',
                "<device-transfer",
            ),
            "self-closing cross-platform-transfer with sibling exclude": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup>\n'
                '        <exclude domain="root" path="." />\n'
                '    </cloud-backup>\n'
                '    <device-transfer>\n'
                '        <exclude domain="root" path="." />\n'
                '    </device-transfer>\n'
                '    <cross-platform-transfer platform="ios" />\n'
                '    <exclude domain="root" path="." />\n'
                '</data-extraction-rules>\n',
                "<cross-platform-transfer",
            ),
            "exclude nested in wrapper inside device-transfer": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup>\n'
                '        <exclude domain="root" path="." />\n'
                '    </cloud-backup>\n'
                '    <device-transfer>\n'
                '        <wrapper>\n'
                '            <exclude domain="root" path="." />\n'
                '        </wrapper>\n'
                '    </device-transfer>\n'
                '</data-extraction-rules>\n',
                "<device-transfer",
            ),
            "commented-out exclude inside device-transfer": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup>\n'
                '        <exclude domain="root" path="." />\n'
                '    </cloud-backup>\n'
                '    <device-transfer>\n'
                '        <!-- <exclude domain="root" path="." /> -->\n'
                '    </device-transfer>\n'
                '</data-extraction-rules>\n',
                "<device-transfer",
            ),
            "duplicate empty device-transfer after valid section": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<data-extraction-rules>\n'
                '    <cloud-backup>\n'
                '        <exclude domain="root" path="." />\n'
                '    </cloud-backup>\n'
                '    <device-transfer>\n'
                '        <exclude domain="root" path="." />\n'
                '    </device-transfer>\n'
                '    <device-transfer />\n'
                '</data-extraction-rules>\n',
                "<device-transfer />",
            ),
            "wrapped exclude inside full-backup-content": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<full-backup-content>\n'
                '    <wrapper>\n'
                '        <exclude domain="root" path="." />\n'
                '    </wrapper>\n'
                '</full-backup-content>\n',
                "<full-backup-content",
            ),
        }
        for label, (text, needle) in cases.items():
            with self.subTest(label=label):
                self.assert_finding({CORE_FILE: CLEAN, BACKUP: text},
                                    f"{BACKUP}:{line_of(text, needle)}", "backup-without-exclude")

    def test_nested_backup_section_does_not_satisfy_top_level_or_parent_exclude(self) -> None:
        nested_with_parent_exclude = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<data-extraction-rules>\n'
            '    <cloud-backup>\n'
            '        <exclude domain="root" path="." />\n'
            '        <device-transfer>\n'
            '            <exclude domain="root" path="." />\n'
            '        </device-transfer>\n'
            '    </cloud-backup>\n'
            '</data-extraction-rules>\n'
        )
        self.assert_finding({CORE_FILE: CLEAN, BACKUP: nested_with_parent_exclude},
                            f"{BACKUP}:2", "backup-without-exclude")

        nested_without_parent_exclude = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<data-extraction-rules>\n'
            '    <cloud-backup>\n'
            '        <device-transfer>\n'
            '            <exclude domain="root" path="." />\n'
            '        </device-transfer>\n'
            '    </cloud-backup>\n'
            '</data-extraction-rules>\n'
        )
        result = run(self.tree({CORE_FILE: CLEAN, BACKUP: nested_without_parent_exclude}))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(f"{BACKUP}:2: backup-without-exclude", result.stderr)
        self.assertIn(f"{BACKUP}:3: backup-without-exclude", result.stderr)

    def test_valid_backup_sections_with_comments_and_attributes_pass(self) -> None:
        valid = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<data-extraction-rules xmlns:tools="http://schemas.android.com/tools">\n'
            '    <!-- Cloud backup exclusions -->\n'
            '    <cloud-backup disableIfNoEncryptionCapabilities="true" tools:ignore="UnusedResources">\n'
            '        <!-- Direct child exclude -->\n'
            '        <exclude domain="root" path="." />\n'
            '    </cloud-backup>\n'
            '    <device-transfer>\n'
            '        <exclude domain="root" path="." />\n'
            '    </device-transfer>\n'
            '    <cross-platform-transfer platform="ios">\n'
            '        <platform-specific-params bundleId="ai.pickyour.ios" teamId="TEAMID" contentVersion="1.0" />\n'
            '        <exclude domain="root" path="." />\n'
            '    </cross-platform-transfer>\n'
            '</data-extraction-rules>\n'
        )
        result = run(self.tree({CORE_FILE: CLEAN, BACKUP: valid}))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_a_rules_file_may_not_leave_out_cloud_backup_or_device_transfer(self) -> None:
        # The platform fully enables a mode that has no section, for all content but no-backup and cache.
        cloud_only = BACKUP_OK.replace('    <device-transfer>\n        <exclude domain="root" path="." />\n'
                                       '    </device-transfer>\n', "")
        transfer_only = BACKUP_OK.replace('    <cloud-backup>\n        <exclude domain="root" path="." />\n'
                                          '        <exclude domain="file" path="." />\n    </cloud-backup>\n', "")
        self.assertNotIn("device-transfer", cloud_only)
        self.assertNotIn("cloud-backup", transfer_only)
        for label, text in (("empty root", '<?xml version="1.0" encoding="utf-8"?>\n<data-extraction-rules />\n'),
                            ("cloud backup only", cloud_only), ("device transfer only", transfer_only)):
            with self.subTest(label=label):
                result = run(self.tree({CORE_FILE: CLEAN, BACKUP: text}))
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn(f"{BACKUP}:{line_of(text, '<data-extraction-rules')}: backup-without-exclude",
                              result.stderr)
        # Cross-platform transfer has no documented default, so leaving it out is allowed.
        self.assertNotIn("cross-platform-transfer", BACKUP_OK)
        self.assertEqual(run(self.tree({CORE_FILE: CLEAN, BACKUP: BACKUP_OK})).returncode, 0)

    def test_a_main_manifest_must_name_its_data_extraction_rules(self) -> None:
        # allowBackup="false" does not stop device-to-device transfer when targeting Android 12 or later.
        missing = MANIFEST_OK.replace('\n        android:dataExtractionRules="@xml/backup_rules"', "")
        self.assertNotIn("dataExtractionRules", missing)
        for relative in (MANIFEST, "other/src/main/AndroidManifest.xml"):
            with self.subTest(relative=relative):
                result = run(self.tree({CORE_FILE: CLEAN, relative: missing}))
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn(f"{relative}:2: manifest-data-extraction-rules", result.stderr)
                self.assertNotIn("manifest-backup", result.stderr)
        empty = MANIFEST_OK.replace('"@xml/backup_rules"', '""')
        self.assert_finding({CORE_FILE: CLEAN, MANIFEST: empty}, f"{MANIFEST}:2", "manifest-data-extraction-rules")
        # A build-type overlay inherits the main manifest's rules file.
        overlay = {CORE_FILE: CLEAN, MANIFEST: MANIFEST_OK, "preview/src/debug/AndroidManifest.xml": missing}
        self.assertEqual(run(self.tree(overlay)).returncode, 0)

    def test_file_provider_paths_may_not_share_external_or_root_storage(self) -> None:
        self.assertEqual(run(self.tree({CORE_FILE: CLEAN, PATHS: PATHS_OK})).returncode, 0)
        for tag in ("external-path", "external-files-path", "external-cache-path", "external-media-path",
                    "root-path"):
            text = PATHS_OK.replace("</paths>", f'    <{tag} name="shared" path="." />\n</paths>')
            with self.subTest(tag=tag):
                self.assert_finding({CORE_FILE: CLEAN, PATHS: text}, f"{PATHS}:4", "shared-file-provider-path")

    def test_test_source_sets_are_not_shipped_and_stay_unchecked(self) -> None:
        files = {CORE_FILE: CLEAN,
                 "core/src/test/kotlin/Probe.kt": "val d = context.getExternalFilesDir(null)\n",
                 "preview/src/androidTest/AndroidManifest.xml": MANIFEST_OK.replace(
                     'allowBackup="false"', 'allowBackup="true"'),
                 "preview/src/testDebug/kotlin/Probe.kt": "val u = Uri.fromFile(file)\n"}
        result = run(self.tree(files))
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_other_resources_parse_and_pass(self) -> None:
        files = {CORE_FILE: CLEAN,
                 "config/src/main/res/values/strings.xml":
                     "<resources><string name=\"a\">getExternalFilesDir</string></resources>\n",
                 "preview/src/main/res/xml/network_security_config.xml":
                     "<network-security-config><base-config cleartextTrafficPermitted=\"false\"/>"
                     "</network-security-config>\n"}
        self.assertEqual(run(self.tree(files)).returncode, 0)

    def test_unreadable_or_malformed_files_fail_closed(self) -> None:
        root = self.tree({CORE_FILE: CLEAN, BACKUP: "<data-extraction-rules><cloud-backup>\n"})
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn(f"{BACKUP}: unreadable-xml", result.stderr)
        root = self.tree({CORE_FILE: CLEAN})
        (root / f"{CORE}/storage/Bad.kt").write_bytes(b"\xff\xfe\x00 not utf-8")
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("unreadable-source", result.stderr)

    def test_missing_roots_unscanned_code_and_empty_trees_fail_closed(self) -> None:
        self.assertEqual(run(self.tree({})).returncode, 1)
        root = self.tree({CORE_FILE: CLEAN})
        (root / "preview/src/main").rmdir()
        result = run(root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("preview/src/main: missing-source-root", result.stderr)
        result = run(self.tree({CORE_FILE: CLEAN, "data/src/main/kotlin/Store.kt": CLEAN}))
        self.assertEqual(result.returncode, 1)
        self.assertIn("data/src/main: unscanned-source-root", result.stderr)


if __name__ == "__main__":
    unittest.main()
