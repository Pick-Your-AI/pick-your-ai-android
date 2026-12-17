"""Text-input privacy guard for shipped Core and Preview sources (part of #89).

Runs in CI through the existing `test_android*.py` discovery step, so the real-tree
case below fails the build as soon as an editable field without the autofill and
keyboard-learning opt-outs, or a clipboard path, lands in a shipped source set.
"""

import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("text_input_privacy", ROOT / "scripts/check_text_input_privacy.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

GOOD = """
val editor = EditText(context).apply {
    id = View.generateViewId()
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
}
"""


def rules(text):
    return [rule for _, rule in check.scan_text(text)]


class EditorConstructionTest(unittest.TestCase):
    def test_configured_editor_passes(self):
        self.assertEqual([], rules(GOOD))

    def test_accepted_forms(self):
        cases = [
            # The opt-out on a container keeps its descendants out of autofill too.
            GOOD.replace("IMPORTANT_FOR_AUTOFILL_NO\n", "IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS\n"),
            GOOD.replace("View.IMPORTANT", "android.view.View.IMPORTANT"),
            GOOD.replace("android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
                         "imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING"),
            GOOD.replace("android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
                         "EditorInfo.IME_ACTION_SEARCH or\n        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING"),
            GOOD.replace("EditText(context)", "android.widget.EditText(context)"),
            GOOD.replace("id = View.generateViewId()", "id = View.generateViewId(); isSaveEnabled = false"),
            GOOD.replace("EditText(context)", "AutoCompleteTextView(context)"),
            "class Holder(private val editors: MutableList<EditText>)\nfun make(): EditText = build()\n",
            "val e = PreviewEditText(context)\nval f = MyEditText(context)\n",
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))

    def test_editor_without_autofill_opt_out_is_rejected(self):
        source = GOOD.replace("    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO\n", "")
        self.assertEqual([(2, "editor-autofill")], check.scan_text(source))

    def test_editor_without_keyboard_learning_opt_out_is_rejected(self):
        source = GOOD.replace(
            "    imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING\n", "")
        self.assertEqual([(2, "editor-keyboard-learning")], check.scan_text(source))

    def test_opt_outs_only_in_a_comment_or_string_do_not_count(self):
        source = """
val editor = EditText(context).apply {
    // importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    hint = "imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING"
}
"""
        self.assertEqual(["editor-autofill", "editor-keyboard-learning"], rules(source))

    def test_unconfigured_constructions_fail_closed(self):
        cases = {
            "val editor = EditText(context)\neditor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO\n": 1,
            "addView(EditText(context))\n": 1,
            "class Notes(context: Context) : EditText(context) {\n}\n": 1,
            "val s = SearchView(context).also { it.isIconified = false }\n": 1,
            "val t = com.google.android.material.textfield.TextInputEditText(context)\n": 1,
            "val a = AppCompatEditText(context, null)\n": 1,
        }
        for source, line in cases.items():
            with self.subTest(source=source):
                self.assertIn((line, "editor-unconfigured"), check.scan_text(source))

    def test_editor_inside_a_string_template_is_checked(self):
        self.assertIn("editor-unconfigured", rules('val s = "${EditText(context)}"'))

    def test_nested_editor_opt_outs_do_not_cover_the_outer_editor(self):
        source = """
val outer = EditText(context).apply {
    val inner = EditText(context).apply {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
}
"""
        self.assertEqual([(2, "editor-autofill"), (2, "editor-keyboard-learning")], check.scan_text(source))

    def test_own_receiver_and_wrapped_values_count(self):
        cases = [
            GOOD.replace("    importantForAutofill", "    this.importantForAutofill"),
            GOOD.replace("    importantForAutofill", "    this@apply.importantForAutofill")
                .replace("    imeOptions", "    this@apply.imeOptions"),
            GOOD.replace("importantForAutofill = View", "importantForAutofill =\n        View"),
            GOOD.replace("    id = View.generateViewId()\n",
                         "    id = View.generateViewId()\n    setOnClickListener { if (busy) return@setOnClickListener }\n"),
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))

    def test_conditional_opt_outs_do_not_count(self):
        cases = [
            GOOD.replace("    importantForAutofill", "    if (debug) importantForAutofill"),
            GOOD.replace("    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO\n",
                         "    if (debug) { importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO }\n"),
            GOOD.replace("    imeOptions", "    run { imeOptions").replace("LEARNING\n}", "LEARNING }\n}"),
        ]
        cases += [
            GOOD.replace("    importantForAutofill", "    if (debug)\n        importantForAutofill"),
            GOOD.replace("    imeOptions", "    if (strict) Unit else\n        imeOptions"),
            GOOD.replace("    importantForAutofill", "    for (i in 0..1)\n        importantForAutofill"),
            GOOD.replace("    importantForAutofill", "    if (relaxed) return@apply\n    importantForAutofill"),
            GOOD.replace("    importantForAutofill", "    label.importantForAutofill"),
        ]
        expected = ["editor-autofill", "editor-autofill", "editor-keyboard-learning", "editor-autofill",
                    "editor-keyboard-learning", "editor-autofill", None, "editor-autofill"]
        self.assertEqual(len(cases), len(expected))
        for source, rule in zip(cases, expected):
            with self.subTest(source=source):
                # An early `return@apply` skips every opt-out after it.
                wanted = ["editor-autofill", "editor-keyboard-learning"] if rule is None else [rule]
                self.assertEqual(wanted, rules(source))


class EditableTextViewTest(unittest.TestCase):
    def test_input_type_or_key_listener_outside_an_editor_is_rejected(self):
        cases = [
            "val f = TextView(context).apply { inputType = InputType.TYPE_CLASS_TEXT }",
            "val f = TextView(context).apply { keyListener = TextKeyListener.getInstance() }",
            "label.setInputType(InputType.TYPE_CLASS_NUMBER)",
            "label.setRawInputType(InputType.TYPE_CLASS_TEXT);",
            "label.setKeyListener(DigitsKeyListener.getInstance())",
            "label.rawInputType = InputType.TYPE_CLASS_TEXT",
            "label.inputType += InputType.TYPE_CLASS_TEXT",
            GOOD.replace("    id = View.generateViewId()\n",
                         "    id = View.generateViewId()\n    setOnClickListener { label.inputType = InputType.TYPE_CLASS_TEXT }\n"),
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertEqual(["editable-text-view"], rules(source))

    def test_switching_editing_off_and_configured_editors_pass(self):
        cases = [
            "label.inputType = InputType.TYPE_NULL",
            "label.keyListener = null",
            "label.setInputType(android.text.InputType.TYPE_NULL)",
            "label.inputType = EditorInfo.TYPE_NULL",
            "val inputType = InputType.TYPE_CLASS_TEXT",
            "if (label.inputType == InputType.TYPE_NULL) Unit",
            GOOD.replace("    id = View.generateViewId()\n",
                         "    id = View.generateViewId()\n    inputType = InputType.TYPE_CLASS_TEXT\n"),
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))


class AssignmentTest(unittest.TestCase):
    def test_ime_assignment_that_drops_the_flag_is_rejected(self):
        cases = [
            "editor.imeOptions = EditorInfo.IME_ACTION_DONE",
            "imeOptions = EditorInfo.IME_ACTION_SEARCH",
            "editor.setImeOptions(EditorInfo.IME_ACTION_DONE)",
            "editor.imeOptions = editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING.inv()",
            "editor.imeOptions = editor.imeOptions xor EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
            "editor.setImeOptions(editor.getImeOptions() & ~EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);",
            "editor.imeOptions -= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
            "editor.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING - EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertIn("keyboard-learning-assignment", rules(source))

    def test_ime_assignment_that_keeps_the_flag_passes(self):
        cases = [
            "editor.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
            "editor.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);",
            "if (editor.imeOptions == EditorInfo.IME_ACTION_DONE) Unit",
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))

    def test_autofill_assignment_must_opt_out(self):
        for source in ("editor.importantForAutofill = mode",
                       "editor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS + 0",
                       "editor.setImportantForAutofill(mode);",
                       "editor.importantForAutofill += View.IMPORTANT_FOR_AUTOFILL_NO"):
            with self.subTest(source=source):
                self.assertIn("autofill-assignment", rules(source))
        for source in ("editor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO",
                       "editor.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);",
                       "if (editor.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO) Unit"):
            with self.subTest(source=source):
                self.assertEqual([], rules(source))


class PatternRulesTest(unittest.TestCase):
    def test_each_rule_is_rejected(self):
        cases = {
            "import android.content.ClipboardManager": "clipboard",
            "val c = getSystemService(Context.CLIPBOARD_SERVICE)": "clipboard",
            "val c = getSystemService(ClipboardManager::class.java)": "clipboard",
            "clipboard.setPrimaryClip(ClipData.newPlainText(\"draft\", title))": "clipboard",
            "clipboard.primaryClip = clip": "clipboard",
            "val m = LocalClipboardManager.current": "clipboard",
            "editor.onTextContextMenuItem(android.R.id.copy)": "clipboard",
            "val id = android.R.id.cut": "clipboard",
            "editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_COPY, null)": "clipboard",
            "editor.performAccessibilityAction(AccessibilityAction.ACTION_CUT.id, null)": "clipboard",
            "editor.onKeyDown(KeyEvent.KEYCODE_COPY, event)": "clipboard",
            "label.let(TextView::setInputType.let { f -> { v: TextView -> f(v, 1) } })": "editable-text-view",
            "val set = EditText::setImeOptions": "keyboard-learning-assignment",
            "val prop = View::importantForAutofill": "autofill-assignment",
            "editor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES": "autofill-opt-in",
            "editor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_AUTO": "autofill-opt-in",
            "editor.setAutofillHints(View.AUTOFILL_HINT_USERNAME)": "autofill-opt-in",
            "editor.autofillHints = arrayOf(\"name\")": "autofill-opt-in",
            "val manager = getSystemService(AutofillManager::class.java)": "autofill-opt-in",
            "override fun getAutofillValue(): AutofillValue? = null": "autofill-opt-in",
            "TextField(value = text, onValueChange = { text = it })": "compose-text-field",
            "OutlinedTextField(value, onChange)": "compose-text-field",
            "BasicTextField(state)": "compose-text-field",
            "SecureTextField(state)": "compose-text-field",
            "OutlinedSecureTextField(state)": "compose-text-field",
            "androidx.compose.material.TextField(value, onChange)": "compose-text-field",
            "androidx.compose.material3.OutlinedSecureTextField(state)": "compose-text-field",
            "import android.widget.EditText as Box": "editor-alias",
            "import com.google.android.material.textfield.TextInputEditText as Field": "editor-alias",
            "typealias Box = android.widget.EditText": "editor-alias",
            "typealias Box = SearchView": "editor-alias",
        }
        for source, rule in cases.items():
            with self.subTest(source=source):
                self.assertIn(rule, rules(source))

    def test_prose_and_strings_are_allowed(self):
        cases = [
            "// Nothing here touches ClipboardManager or AutofillManager.",
            "/* setPrimaryClip(ClipData) and TextField( stay out. */",
            'val s = "copy to the clipboard with ClipData"',
            'val raw = """IMPORTANT_FOR_AUTOFILL_YES"""',
            "val f = PreviewTextField(context)",
            "import android.widget.EditText",
            "import android.widget.TextView as Label",
            "typealias Editors = MutableList<EditText>",
        ]
        for source in cases:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))


class XmlTest(unittest.TestCase):
    NS = 'xmlns:android="http://schemas.android.com/apk/res/android"'

    def test_layout_editor_needs_both_opt_outs(self):
        good = (f'<LinearLayout {self.NS}>\n  <EditText android:importantForAutofill="no"\n'
                '    android:imeOptions="actionDone|flagNoPersonalizedLearning"/>\n</LinearLayout>')
        self.assertEqual([], check.scan_xml("preview/src/main/res/layout/a.xml", good))
        bad = (f'<LinearLayout {self.NS}>\n  <EditText android:imeOptions="actionDone"/>\n'
               '  <com.google.android.material.textfield.TextInputEditText\n'
               '    android:importantForAutofill="auto" android:imeOptions="flagNoPersonalizedLearning"/>\n'
               '</LinearLayout>')
        self.assertEqual([
            "preview/src/main/res/layout/a.xml:2: editor-autofill",
            "preview/src/main/res/layout/a.xml:2: editor-keyboard-learning",
            "preview/src/main/res/layout/a.xml:4: autofill-opt-in",
            "preview/src/main/res/layout/a.xml:3: editor-autofill",
        ], check.scan_xml("preview/src/main/res/layout/a.xml", bad))

    def test_attributes_that_make_a_text_view_editable_need_both_opt_outs(self):
        for attribute in ('android:inputType="text"', 'android:editable="true"', 'android:numeric="integer"',
                          'android:digits="0123456789"', 'android:phoneNumber="true"',
                          'android:autoText="true"', 'android:capitalize="words"',
                          # Any capitalize value, `none` included, attaches a key listener.
                          'android:capitalize="none"', 'android:inputMethod="android.text.method.TextKeyListener"',
                          'android:editable="@bool/editable"', 'android:phoneNumber="?attr/phone"'):
            text = f'<FrameLayout {self.NS}>\n  <TextView {attribute}/>\n</FrameLayout>'
            with self.subTest(attribute=attribute):
                self.assertEqual(["x.xml:2: editor-autofill", "x.xml:2: editor-keyboard-learning"],
                                 check.scan_xml("x.xml", text))
        for attribute in ('android:inputType="none"', 'android:editable="false"',
                          'android:inputType="text" android:importantForAutofill="no" '
                          'android:imeOptions="flagNoPersonalizedLearning"'):
            text = f'<FrameLayout {self.NS}>\n  <TextView {attribute}/>\n</FrameLayout>'
            with self.subTest(attribute=attribute):
                self.assertEqual([], check.scan_xml("x.xml", text))

    def test_view_tag_with_an_editor_class_is_an_editor(self):
        text = f'<FrameLayout {self.NS}>\n  <view class="android.widget.EditText"/>\n</FrameLayout>'
        self.assertEqual(["x.xml:2: editor-autofill", "x.xml:2: editor-keyboard-learning"],
                         check.scan_xml("x.xml", text))

    def test_style_items_that_make_text_views_editable_are_rejected(self):
        text = ('<resources>\n  <style name="Field">\n    <item name="android:inputType">text</item>\n'
                '    <item name="android:textSize">14sp</item>\n  </style>\n</resources>')
        self.assertEqual(["x.xml:3: editable-style"], check.scan_xml("x.xml", text))

    def test_autofill_hints_on_any_element_are_rejected(self):
        text = f'<FrameLayout {self.NS}>\n  <TextView android:autofillHints="name"/>\n</FrameLayout>'
        self.assertEqual(["x.xml:2: autofill-opt-in"], check.scan_xml("x.xml", text))

    def test_malformed_xml_fails_closed(self):
        self.assertEqual(["x.xml: unreadable-xml"], check.scan_xml("x.xml", "<EditText"))


class TreeTest(unittest.TestCase):
    def run_main(self, root):
        err, out = io.StringIO(), io.StringIO()
        with contextlib.redirect_stderr(err), contextlib.redirect_stdout(out):
            code = check.main(["--root", str(root)])
        return code, out.getvalue() + err.getvalue()

    def test_real_tree_is_clean(self):
        code, output = self.run_main(ROOT)
        self.assertEqual(0, code, output)
        self.assertIn("opt out of autofill and keyboard learning", output)

    def test_empty_tree_fails_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            code, _ = self.run_main(Path(temp))
        self.assertEqual(1, code)

    def test_finding_names_file_line_and_rule_only(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for relative in check._boundary.SOURCE_ROOTS:
                (root / relative).mkdir(parents=True)
            source = root / "preview/src/main/kotlin/Draft.kt"
            source.parent.mkdir(parents=True)
            source.write_text("val secretDraftTitle = 1\nval e = EditText(context)\n", encoding="utf-8")
            code, output = self.run_main(root)
        self.assertEqual(1, code)
        self.assertIn("preview/src/main/kotlin/Draft.kt:2: editor-unconfigured", output)
        self.assertNotIn("secretDraftTitle", output)

    def test_unscanned_source_set_fails_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for relative in check._boundary.SOURCE_ROOTS:
                (root / relative).mkdir(parents=True)
            (root / "preview/src/main/A.kt").write_text("val a = 1\n", encoding="utf-8")
            debug = root / "preview/src/debug/B.kt"
            debug.parent.mkdir(parents=True)
            debug.write_text("val b = 2\n", encoding="utf-8")
            code, output = self.run_main(root)
        self.assertEqual(1, code)
        self.assertIn("preview/src/debug: unscanned-source-root", output)


if __name__ == "__main__":
    unittest.main()
