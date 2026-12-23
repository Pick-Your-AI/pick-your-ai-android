"""Reduced-motion source guard for the synthetic preview (#106, partial)."""

import contextlib
import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("preview_motion", ROOT / "scripts/check_preview_motion.py")
check = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = check  # dataclasses resolve annotations through the module
spec.loader.exec_module(check)

ACTIVITY = "preview/src/main/kotlin/ai/pickyour/android/preview/Example.kt"
STYLES = "preview/src/main/res/values/styles.xml"


def tree(files):
    directory = tempfile.TemporaryDirectory()
    root = Path(directory.name)
    for relative, text in files.items():
        path = root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    return directory, root


def codes(files):
    directory, root = tree(files)
    with directory:
        return [finding.code for finding in check.inspect(root).findings]


def run(root):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        status = check.main(["--root", str(root)])
    return status, out.getvalue(), err.getvalue()


class PreviewMotionTest(unittest.TestCase):
    def test_current_preview_owns_no_motion_and_scrolls_immediately(self):
        report = check.inspect(ROOT)
        self.assertEqual((), report.findings)
        self.assertGreater(report.files, 0)
        self.assertGreater(report.immediate_scrolls, 0)
        status, out, err = run(ROOT)
        self.assertEqual((0, ""), (status, err))
        self.assertIn("no installed-device or platform-motion claim", out)

    def test_animation_apis_are_rejected(self):
        for call in ("view.animate().alpha(0f)", "ValueAnimator.ofFloat(0f, 1f)",
                     "ObjectAnimator.ofFloat(view, \"alpha\", 1f)", "TransitionManager.beginDelayedTransition(root)",
                     "root.layoutTransition = LayoutTransition()", "view.startAnimation(fade)",
                     "scroll.smoothScrollTo(0, 10)", "scroll.fullScroll(View.FOCUS_DOWN)",
                     "scroll.pageScroll(View.FOCUS_DOWN)", "overridePendingTransition(0, 0)",
                     "view.postOnAnimation { }", "val fade = android.view.animation.AlphaAnimation(0f, 1f)",
                     "view.apply { animate() }", "with(view) { animate().alpha(0f) }",
                     "val scroller = OverScroller(context)", "val scroller = Scroller(context)",
                     "scroll.fling(400)", "val flipper = ViewFlipper(context)",
                     "switcher.setInAnimation(context, android.R.anim.fade_in)",
                     "transaction.setCustomAnimations(0, 0)", "val fade = R.anim.fade"):
            with self.subTest(call=call):
                self.assertIn("MOTION_API", codes({ACTIVITY: f"fun f() {{\n    {call}\n}}\n"}))

    def test_comments_and_strings_are_not_motion(self):
        source = ('// view.animate() would move this\n'
                  '/* ValueAnimator /* nested */ smoothScrollTo */\n'
                  'val label = "smoothScrollTo and ValueAnimator are just words"\n'
                  'val raw = """TransitionManager"""\n'
                  'val url = "https://example.invalid/animate()"\n')
        self.assertEqual([], codes({ACTIVITY: source}))

    def test_kotlin_string_templates_are_code(self):
        for source in ('val s = "${view.animate()}"\n',
                       'val s = "fading: ${view.animate().alpha(0f)} done"\n',
                       'val t = """${ValueAnimator.ofFloat(0f, 1f).apply { start() }}"""\n',
                       'val u = "${label("}") + ValueAnimator.ofFloat(0f, 1f)}"\n',
                       'val v = "outer ${"inner ${scroll.smoothScrollTo(0, 1)}"}"\n'):
            with self.subTest(source=source):
                self.assertEqual(["MOTION_API"], codes({ACTIVITY: source}))
        self.assertEqual([], codes({ACTIVITY: 'val w = "${count} items, \\${view.animate()} and $animate"\n'
                                              "val x = \"\"\"$name ${\"ValueAnimator\"} ${'}'}\"\"\"\n"}))
        java = ACTIVITY.replace(".kt", ".java")
        self.assertEqual([], codes({java: 'String s = "${view.animate()}";\n'}))

    def test_comments_inside_kotlin_templates_are_not_motion(self):
        source = ('val label = "Count: ${/* old /* view.animate() */ call */ count}"\n'
                  'val hint = """${\n    // no smoothScrollTo here\n    count\n}"""\n')
        self.assertEqual([], codes({ACTIVITY: source}))

    def test_braces_in_template_comments_do_not_hide_motion(self):
        for comment in ("// }", "/* } */"):
            with self.subTest(comment=comment):
                source = ('val moved = """${\n'
                          f'    {comment}\n'
                          '    target.requestRectangleOnScreen(rect, false)\n'
                          '}"""\n')
                findings, _ = check.check_source(ACTIVITY, source)
                self.assertEqual([check.Finding("ANIMATED_SCROLL_REQUEST", ACTIVITY, 3)], findings)

    def test_focus_scrolls_must_be_immediate(self):
        accepted = "target.requestRectangleOnScreen(android.graphics.Rect(0, 0, target.width, target.height), true)\n"
        directory, root = tree({ACTIVITY: accepted})
        with directory:
            report = check.inspect(root)
        self.assertEqual(((), 1), (report.findings, report.immediate_scrolls))
        for call in ("target.requestRectangleOnScreen(rect)", "target.requestRectangleOnScreen(rect, false)",
                     "target.requestRectangleOnScreen(rect, immediate)",
                     "scroll.requestChildRectangleOnScreen(child, rect, false)",
                     "target.requestRectangleOnScreen(Rect(0, 0, w, h)"):
            with self.subTest(call=call):
                self.assertEqual(["ANIMATED_SCROLL_REQUEST"], codes({ACTIVITY: call + "\n"}))
        for call in ("scroll.requestChildRectangleOnScreen(child, rect, true)",
                     "target.requestRectangleOnScreen(\n    rect,\n    true,\n)",
                     "target.requestRectangleOnScreen(rect, immediate = true)"):
            with self.subTest(call=call):
                self.assertEqual([], codes({ACTIVITY: call + "\n"}))

    def test_motion_resources_and_attributes_are_rejected(self):
        self.assertIn("MOTION_RESOURCE_DIRECTORY", codes({"preview/src/main/res/anim/fade.xml": "<alpha />\n"}))
        self.assertIn("MOTION_RESOURCE_DIRECTORY", codes({"preview/src/main/res/animator-v21/lift.xml": "<selector />\n"}))
        self.assertIn("MOTION_RESOURCE_DIRECTORY", codes({"preview/src/main/res/transition/move.xml": "<fade />\n"}))
        self.assertEqual(["MOTION_ELEMENT"], codes({"preview/src/main/res/drawable/spin.xml": "<animated-vector />\n"}))
        self.assertEqual(["MOTION_ELEMENT"], codes({"preview/src/main/res/drawable/frames.xml": "<animation-list />\n"}))
        for attribute in ('<item name="android:windowAnimationStyle">@null</item>',
                          '<item name="android:windowEnterTransition">@null</item>',
                          '<item name="android:windowActivityTransitions">true</item>',
                          '<LinearLayout android:animateLayoutChanges="true" />',
                          '<Button android:stateListAnimator="@null" />',
                          '<selector android:enterFadeDuration="200" />',
                          '<ViewFlipper android:inAnimation="@android:anim/fade_in" />',
                          '<item name="android:windowBackground">@android:anim/fade_in</item>'):
            with self.subTest(attribute=attribute):
                self.assertEqual(["MOTION_ATTRIBUTE"], codes({STYLES: f"<resources>\n{attribute}\n</resources>\n"}))

    def test_static_drawables_comments_and_unrelated_window_attributes_pass(self):
        self.assertEqual([], codes({
            STYLES: '<resources>\n<!-- android:windowAnimationStyle stays unset -->\n'
                    '<item name="android:windowLightStatusBar">true</item>\n'
                    '<item name="android:statusBarColor">?android:attr/colorBackground</item>\n</resources>\n',
            "preview/src/main/res/drawable/icon.xml": "<vector><path /></vector>\n",
            "preview/src/main/res/drawable/badge.xml": "<scale android:scaleWidth=\"50%\" />\n",
        }))

    def test_failures_name_code_path_and_line_only(self):
        directory, root = tree({ACTIVITY: "fun f() {\n\n    view.animate()\n}\n"})
        with directory:
            status, out, err = run(root)
        self.assertEqual((1, ""), (status, out))
        self.assertIn(f"MOTION_API {ACTIVITY}:3", err)
        self.assertIn("FAIL: 1 app-owned motion finding(s)", err)

    def test_symlinked_files_and_directories_are_reported_not_skipped(self):
        directory, root = tree({ACTIVITY: "fun f() = Unit\n"})
        with directory, tempfile.TemporaryDirectory() as outside:
            elsewhere = Path(outside)
            (elsewhere / "drawable").mkdir()
            (elsewhere / "drawable/spin.xml").write_text("<animated-vector />\n", encoding="utf-8")
            (elsewhere / "Moving.kt").write_text("val a = ValueAnimator.ofFloat(0f, 1f)\n", encoding="utf-8")
            resources = root / "preview/src/main/res"
            resources.mkdir(parents=True)
            (resources / "drawable").symlink_to(elsewhere / "drawable", target_is_directory=True)
            (root / "preview/src/main/kotlin/ai/pickyour/android/preview/Moving.kt").symlink_to(elsewhere / "Moving.kt")
            findings = check.inspect(root).findings
        self.assertEqual([("SYMLINK_NOT_INSPECTED", "preview/src/main/kotlin/ai/pickyour/android/preview/Moving.kt"),
                          ("SYMLINK_NOT_INSPECTED", "preview/src/main/res/drawable")],
                         sorted((finding.code, finding.path) for finding in findings))

    def test_missing_or_empty_preview_fails_closed(self):
        with tempfile.TemporaryDirectory() as empty:
            with self.assertRaises(SystemExit):
                check.inspect(Path(empty))
        directory, root = tree({"preview/src/main/assets/data.json": "{}\n"})
        with directory:
            status, _, err = run(root)
        self.assertEqual(1, status)
        self.assertIn("NO_PREVIEW_SOURCE_INSPECTED", err)


if __name__ == "__main__":
    unittest.main()
