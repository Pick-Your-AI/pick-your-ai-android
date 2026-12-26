"""Tests for scripts/check_config_consumers.py (the look-configuration consumer rule).

Stdlib unittest, no third-party imports: the repo's Python tier is unittest, and
this file is named test_android_* so the CI job at .github/workflows/core.yml
(`python -m unittest discover -s scripts/tests -p 'test_android*.py'`) runs it
without any workflow edit. The look configuration module is intentionally not
registered in the Gradle build yet: wiring it edits pinned foundation inputs
(settings.gradle.kts, preview/build.gradle.kts), so registration is a follow-up
that needs the maintainer's decision on how pins are updated. The consumer rule
still holds here, enforced by this checker running in the plain Python check tier.
Every test drives the real script through subprocess against a fixture tree it
builds in a TemporaryDirectory (or the real repository for
test_real_tree_config_module_is_clean), so each rule is proven by the script
actually failing. No rule is asserted by reading the script's source.
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
CHECKER = Path(__file__).resolve().parents[1] / "check_config_consumers.py"

COLORS_GOOD = """<resources>
    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->
    <color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

COLORS_NO_COMMENT = """<resources>
    <color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

COLORS_MISSING_FILE = """<resources>
    <!-- consumer: preview/src/main/res/values/stylez.xml#PreviewTheme -->
    <color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

COLORS_ANCHOR_ABSENT = """<resources>
    <!-- consumer: preview/src/main/res/values/styles.xml#NoSuchStyle -->
    <color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

THEME_XML = """<resources>
    <style name="PreviewTheme" parent="android:style/Theme.Material.Light.NoActionBar">
        <item name="android:statusBarColor">?android:attr/colorBackground</item>
    </style>
</resources>
"""

COLOR_ON_OPENING_LINE_NO_CONSUMER = """<resources><color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

BOOL_GOOD = """<resources>
    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->
    <bool name="pyai_bool_feature">true</bool>
</resources>
"""

BOOL_NO_CONSUMER = """<resources>
    <bool name="pyai_bool_feature">true</bool>
</resources>
"""

INTEGER_GOOD = """<resources>
    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->
    <integer name="pyai_int_max">100</integer>
</resources>
"""

INTEGER_NO_CONSUMER = """<resources>
    <integer name="pyai_int_max">100</integer>
</resources>
"""

ATTRIBUTE_OPENING_NO_CONSUMER = """<resources xmlns:tools="http://schemas.android.com/tools"><color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

PROLOG_LINE_NO_CONSUMER = """<?xml version="1.0" encoding="utf-8"?><resources><color name="pyai_color_bg">#f4f8f7</color>
</resources>
"""

DRAWABLE_NO_CONSUMER = """<resources>
    <drawable name="pyai_color_drawable">#ff0000</drawable>
</resources>
"""

PLURALS_NO_CONSUMER = """<resources>
    <plurals name="pyai_plurals_count">
    </plurals>
</resources>
"""

FRACTION_NO_CONSUMER = """<resources>
    <fraction name="pyai_fraction_ratio">0.5</fraction>
</resources>
"""


class ConfigConsumerCheckTest(unittest.TestCase):
    def make_config(self, colors: str, extra_files: list[str] | None = None) -> Path:
        """A fixture repository: the config module under test plus a consumer
        file whose anchor the comments can (or cannot) name."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/colors.xml", colors)
        self.write(root / "preview/src/main/res/values/styles.xml", THEME_XML)
        for rel in extra_files or []:
            body = "// placeholder\n" if rel.endswith(".kt") else "x\n"
            self.write(root / rel, body)
        return root

    @staticmethod
    def write(path: Path, text: str) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    @staticmethod
    def run_checker(tree: Path) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(CHECKER), "--tree", str(tree)],
            capture_output=True,
            text=True,
            timeout=120,
        )

    def test_value_without_consumer_comment_fails(self) -> None:
        r = self.run_checker(self.make_config(COLORS_NO_COMMENT))
        self.assertNotEqual(r.returncode, 0, "a value with no consumer comment must be red")
        self.assertIn("pyai_color_bg", r.stdout, r.stdout)

    def test_consumer_naming_missing_file_fails(self) -> None:
        r = self.run_checker(self.make_config(COLORS_MISSING_FILE))
        self.assertNotEqual(r.returncode, 0, "a consumer naming a missing file must be red")
        self.assertIn("stylez.xml", r.stdout, r.stdout)

    def test_consumer_anchor_not_found_fails(self) -> None:
        r = self.run_checker(self.make_config(COLORS_ANCHOR_ABSENT))
        self.assertNotEqual(r.returncode, 0, "a consumer whose anchor is absent must be red")
        self.assertIn("NoSuchStyle", r.stdout, r.stdout)

    def test_code_file_inside_config_fails(self) -> None:
        tree = self.make_config(
            COLORS_GOOD,
            ["config/src/main/kotlin/ai/pickyour/android/config/Tokens.kt"],
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "code inside :config must be red")
        self.assertIn("Tokens.kt", r.stdout, r.stdout)

    def test_night_value_without_consumer_comment_fails(self) -> None:
        tree = self.make_config(COLORS_GOOD)
        self.write(
            tree / "config/src/main/res/values-night/colors.xml",
            '<resources>\n    <color name="pyai_color_bg">#080e16</color>\n</resources>\n',
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a values-night value is a value too")
        self.assertIn("values-night", r.stdout, r.stdout)

    def test_clean_module_passes(self) -> None:
        r = self.run_checker(self.make_config(COLORS_GOOD))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_drawable_xml_inside_config_fails(self) -> None:
        tree = self.make_config(
            COLORS_GOOD,
            ["config/src/main/res/drawable/bg.xml"],
        )
        self.write(
            tree / "config/src/main/res/drawable/bg.xml",
            '<shape xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <solid android:color="#ff0000"/>\n'
            "</shape>\n",
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a colour outside values*/ is a smuggled value")
        self.assertIn("bg.xml", r.stdout, r.stdout)

    def test_color_on_opening_line_without_consumer_fails(self) -> None:
        """A color on the opening <resources> line without a consumer comment must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/colors.xml", COLOR_ON_OPENING_LINE_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "color on opening line without consumer must be red")
        self.assertIn("pyai_color_bg", r.stdout, r.stdout)

    def test_bool_without_consumer_fails(self) -> None:
        """A bool value without a consumer comment must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/bools.xml", BOOL_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "bool without consumer must be red")
        self.assertIn("pyai_bool_feature", r.stdout, r.stdout)

    def test_bool_with_consumer_passes(self) -> None:
        """A bool value with a consumer comment must pass."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/bools.xml", BOOL_GOOD)
        self.write(root / "preview/src/main/res/values/styles.xml", THEME_XML)
        r = self.run_checker(root)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_integer_without_consumer_fails(self) -> None:
        """An integer value without a consumer comment must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/integers.xml", INTEGER_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "integer without consumer must be red")
        self.assertIn("pyai_int_max", r.stdout, r.stdout)

    def test_integer_with_consumer_passes(self) -> None:
        """An integer value with a consumer comment must pass."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/integers.xml", INTEGER_GOOD)
        self.write(root / "preview/src/main/res/values/styles.xml", THEME_XML)
        r = self.run_checker(root)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_consumer_path_outside_tree_fails(self) -> None:
        """A consumer path that resolves outside the fixture tree must be red.
        Uses a unique parent directory so the sibling file is not a fixed name in /tmp.
        """
        parent = Path(tempfile.mkdtemp(prefix="configcheck_parent_"))
        self.addCleanup(shutil.rmtree, parent, True)
        tree = parent / "repo"
        tree.mkdir()
        self.write(tree / "config/src/main/res/values/colors.xml", COLORS_GOOD)
        self.write(tree / "preview/src/main/res/values/styles.xml", THEME_XML)
        outside = parent / "outside_consumer.txt"
        outside.write_text("ANCHOR_OUTSIDE_TREE\n", encoding="utf-8")
        self.addCleanup(outside.unlink, missing_ok=True)
        escape = os.path.relpath(outside, tree)
        self.write(
            tree / "config/src/main/res/values/colors.xml",
            "<resources>\n"
            f"    <!-- consumer: {escape}#ANCHOR_OUTSIDE_TREE -->\n"
            '    <color name="pyai_color_bg">#f4f8f7</color>\n'
            "</resources>\n",
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a consumer path outside the tree must be red")
        self.assertIn("resolves outside the tree", r.stdout, r.stdout)

    def test_two_values_on_one_line_fails(self) -> None:
        tree = self.make_config(
            "<resources>\n"
            "    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->\n"
            '    <color name="pyai_color_bg">#f4f8f7</color><color name="pyai_color_surface">#ffffff</color>\n'
            "</resources>\n"
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "two values on one line must be red")
        self.assertIn("more than one value on a line", r.stdout, r.stdout)

    def test_consumer_comment_after_value_fails(self) -> None:
        tree = self.make_config(
            "<resources>\n"
            '    <color name="pyai_color_bg">#f4f8f7</color> <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->\n'
            '    <color name="pyai_color_surface">#ffffff</color>\n'
            "</resources>\n"
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a consumer comment after the value must be red")
        self.assertIn("line BEFORE", r.stdout, r.stdout)

    def test_orphan_consumer_comment_fails(self) -> None:
        tree = self.make_config(
            "<resources>\n"
            "    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->\n"
            "</resources>\n"
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a consumer comment with no value must be red")
        self.assertIn("consumer comment with no value", r.stdout, r.stdout)

    def test_nested_values_folder_fails(self) -> None:
        tree = self.make_config(COLORS_GOOD)
        self.write(
            tree / "config/src/main/res/values/sub/bg.xml",
            '<resources>\n    <color name="b">#ff0000</color>\n</resources>\n',
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a colour in a nested values/ folder is a smuggled value")
        self.assertIn("sub", r.stdout, r.stdout)

    def consumer_case(self, path: str, files: dict[str, str], anchor: str = "TokenName") -> subprocess.CompletedProcess:
        """A tree whose one value cites `path#anchor`; `files` are written first (a value
        is a file's text, or `->target` makes a symlink)."""
        tree = self.make_config(
            "<resources>\n"
            f"    <!-- consumer: {path}#{anchor} -->\n"
            '    <color name="pyai_color_a">#ff0000</color>\n'
            "</resources>\n"
        )
        for rel, body in files.items():
            if body.startswith("->"):
                link = tree / rel
                link.parent.mkdir(parents=True, exist_ok=True)
                link.symlink_to(tree / body[2:])
            else:
                self.write(tree / rel, body)
        return self.run_checker(tree)

    def assertRefused(self, r: subprocess.CompletedProcess, why: str) -> None:
        self.assertNotEqual(r.returncode, 0, r.stdout)
        self.assertIn(why, r.stdout, r.stdout)

    NOT_READER = "is not code or a resource that reads the value (RULE 1)"

    def test_consumer_that_only_mentions_the_anchor_fails(self) -> None:
        for path in (
            "docs/decisions/0016-android-config-module-values-only.md",
            "docs/notes.kt",
            "scripts/check_config_consumers.py",
            "scripts/tests/test_android_config_consumers.py",
            "scripts/helper.kt",
        ):
            with self.subTest(path=path):
                self.assertRefused(self.consumer_case(path, {path: "TokenName\n"}), self.NOT_READER)

    def test_consumer_with_a_suffix_a_build_does_not_read_fails(self) -> None:
        for path in ("app/src/main/Foo.KT", "app/src/main/Foo.Xml", "app/src/main/Foo.txt", "app/src/main/Foo"):
            with self.subTest(path=path):
                self.assertRefused(self.consumer_case(path, {path: "TokenName\n"}), self.NOT_READER)

    def test_consumer_reaching_docs_through_dotdot_fails(self) -> None:
        r = self.consumer_case("app/../docs/x.md", {"docs/x.md": "TokenName\n"})
        self.assertRefused(r, self.NOT_READER)

    def test_consumer_in_a_hidden_folder_fails(self) -> None:
        r = self.consumer_case(".github/workflows/x.xml", {".github/workflows/x.xml": "TokenName\n"})
        self.assertRefused(r, self.NOT_READER)

    def test_consumer_reached_through_a_symlink_fails(self) -> None:
        files = {"docs/x.md": "TokenName\n", "app/src/main/Link.kt": "->docs/x.md"}
        self.assertRefused(self.consumer_case("app/src/main/Link.kt", files), "symlink")
        files = {"app/src/main/Real.kt": "TokenName\n", "app/src/main/Link.kt": "->app/src/main/Real.kt"}
        self.assertRefused(self.consumer_case("app/src/main/Link.kt", files), "symlink")

    def test_consumer_that_is_a_test_fails(self) -> None:
        for path in (
            "app/src/test/kotlin/Foo.kt",
            "app/src/androidTest/kotlin/Foo.kt",
            "app/src/main/kotlin/FooTest.kt",
            "app/src/main/kotlin/FooTests.kt",
        ):
            with self.subTest(path=path):
                self.assertRefused(self.consumer_case(path, {path: "TokenName\n"}), "is a test (RULE 1)")

    def test_consumer_anchor_too_short_to_mean_anything_fails(self) -> None:
        path = "app/src/main/Foo.kt"
        self.assertRefused(self.consumer_case(path, {path: "abc\n"}, anchor="a"), "too short")

    def test_consumer_that_is_real_code_passes(self) -> None:
        for path in ("app/src/main/kotlin/Foo.kt", "app/Build.kts", "app/src/main/java/Foo.java", "app/src/main/res/values/x.xml"):
            with self.subTest(path=path):
                r = self.consumer_case(path, {path: "TokenName\n"})
                self.assertEqual(r.returncode, 0, r.stdout)

    def test_real_tree_config_module_is_clean(self) -> None:
        r = self.run_checker(REPO_ROOT)
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_color_on_attribute_bearing_opening_line_without_consumer_fails(self) -> None:
        """A color on an attribute-bearing opening line without a consumer must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/colors.xml", ATTRIBUTE_OPENING_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "color on attribute-bearing opening line must be red")
        self.assertIn("pyai_color_bg", r.stdout, r.stdout)

    def test_color_after_xml_prolog_without_consumer_fails(self) -> None:
        """A color after an XML prolog on the same line without a consumer must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/colors.xml", PROLOG_LINE_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "color after xml prolog without consumer must be red")
        self.assertIn("pyai_color_bg", r.stdout, r.stdout)

    def test_drawable_value_without_consumer_fails(self) -> None:
        """A drawable color value without a consumer comment must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/colors.xml", DRAWABLE_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "drawable color value without consumer must be red")
        self.assertIn("pyai_color_drawable", r.stdout, r.stdout)

    def test_plurals_value_without_consumer_fails(self) -> None:
        """A plurals value without a consumer comment must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/plurals.xml", PLURALS_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "plurals value without consumer must be red")
        self.assertIn("pyai_plurals_count", r.stdout, r.stdout)

    def test_fraction_value_without_consumer_fails(self) -> None:
        """A fraction value without a consumer comment must be red."""
        root = Path(tempfile.mkdtemp(prefix="configcheck_"))
        self.addCleanup(shutil.rmtree, root, True)
        self.write(root / "config/src/main/res/values/fractions.xml", FRACTION_NO_CONSUMER)
        r = self.run_checker(root)
        self.assertNotEqual(r.returncode, 0, "fraction value without consumer must be red")
        self.assertIn("pyai_fraction_ratio", r.stdout, r.stdout)


    def test_value_after_an_ordinary_comment_on_the_same_line_fails(self) -> None:
        tree = self.make_config(
            "<resources>\n"
            '    <!-- note --> <color name="pyai_color_bg">#f4f8f7</color>\n'
            "</resources>\n"
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a value after a comment must still need a consumer")
        self.assertIn("pyai_color_bg", r.stdout, r.stdout)

    def test_value_after_an_empty_comment_on_the_opening_line_fails(self) -> None:
        tree = self.make_config('<!----><resources><color name="pyai_color_bg">#f4f8f7</color>\n</resources>\n')
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a value after an empty comment must still need a consumer")
        self.assertIn("pyai_color_bg", r.stdout, r.stdout)

    def test_an_ordinary_comment_line_before_a_consumer_comment_still_passes(self) -> None:
        tree = self.make_config(
            "<resources>\n"
            "    <!-- a note about the next value -->\n"
            "    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->\n"
            '    <color name="pyai_color_bg">#f4f8f7</color>\n'
            "</resources>\n"
        )
        r = self.run_checker(tree)
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_consumer_inside_config_itself_fails(self) -> None:
        tree = self.make_config(
            "<resources>\n"
            "    <!-- consumer: config/src/main/res/values/colors.xml#pyai_color_bg -->\n"
            '    <color name="pyai_color_bg">#f4f8f7</color>\n'
            "</resources>\n"
        )
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a value cannot be its own consumer")
        self.assertIn("inside :config itself", r.stdout, r.stdout)

    def test_macro_value_without_consumer_fails(self) -> None:
        tree = self.make_config('<resources>\n    <macro name="pyai_macro">#f00</macro>\n</resources>\n')
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a macro value without a consumer must be red")
        self.assertIn("pyai_macro", r.stdout, r.stdout)

    def test_non_utf8_values_file_fails_without_a_traceback(self) -> None:
        tree = self.make_config(COLORS_GOOD)
        (tree / "config/src/main/res/values/colors.xml").write_bytes(b"<resources>\xff\xfe</resources>\n")
        r = self.run_checker(tree)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertNotIn("Traceback", r.stderr)
        self.assertIn("not valid UTF-8", r.stdout, r.stdout)

    def test_symlink_under_config_fails(self) -> None:
        tree = self.make_config(COLORS_GOOD)
        target = tree / "preview/src/main/res/values"
        link = tree / "config/src/main/res/values-link"
        try:
            os.symlink(target, link, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest("symlinks are not available here")
        r = self.run_checker(tree)
        self.assertNotEqual(r.returncode, 0, "a symlink under config/ must be red")
        self.assertIn("symlink", r.stdout, r.stdout)


    def test_multi_qualifier_values_directory_is_allowed(self) -> None:
        root = self.make_config(COLORS_GOOD)
        self.write(root / "config/src/main/res/values-night-v27/colors.xml", COLORS_GOOD)
        result = self.run_checker(root)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_attributed_resources_and_other_values_require_consumers(self) -> None:
        for value in ('<array name="choices"><item>One</item></array>',
                      '<plurals name="count"><item quantity="one">One</item></plurals>',
                      '<fraction name="ratio">50%</fraction>'):
            with self.subTest(value=value):
                tree = self.make_config(f'<resources xmlns:tools="http://schemas.android.com/tools">{value}</resources>')
                result = self.run_checker(tree)
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn('has no', result.stdout)

    def test_annotated_style_with_nested_item_passes(self) -> None:
        tree = self.make_config(
            '<resources>\n'
            '    <!-- consumer: preview/src/main/res/values/styles.xml#PreviewTheme -->\n'
            '    <style name="FixtureStyle"><item name="android:padding">8dp</item></style>\n'
            '</resources>\n'
        )
        result = self.run_checker(tree)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_malformed_values_xml_fails(self) -> None:
        tree = self.make_config(COLORS_GOOD.replace('</resources>', ''))
        result = self.run_checker(tree)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn('invalid values XML', result.stdout)

if __name__ == "__main__":
    unittest.main()
