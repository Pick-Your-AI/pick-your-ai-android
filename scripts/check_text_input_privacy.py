#!/usr/bin/env python3
"""Keep typed private text away from autofill, keyboard learning and the clipboard (part of #89).

Draft titles, workload context, catalog searches and every typed setting are private
workload content. Today each editable field in the preview asks the keyboard for no
personalized learning, and the typed settings editors also turn autofill off, so a
keyboard app does not learn the text and an autofill service is not handed it. Nothing
in the app's own code writes to the clipboard, where other apps could read it. One new
field built without those flags, one `imeOptions` assignment that drops the flag, one
autofill hint or one clipboard write would quietly undo that, and every happy-path test
would still pass.

This guard checks the source before anything is built:

- In Kotlin, Java and `.kts` sources in `core/src/main` and `preview/src/main`, every
  construction of an editable text view (`EditText`, `AutoCompleteTextView`,
  `MultiAutoCompleteTextView`, `SearchView`, `TextInputEditText`, the AppCompat
  variants, `ExtractEditText`) must be configured in place with `.apply { ... }`, and
  that block must set `imeOptions` with `IME_FLAG_NO_PERSONALIZED_LEARNING` and set
  `importantForAutofill` to `View.IMPORTANT_FOR_AUTOFILL_NO` or
  `View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`. Only plain statements of that
  block on the editor itself count: an opt-out inside `if`, `run { }` or a nested
  editor's block, the body of an `if`/`else`/`for`/`while`/`when` branch on the line
  before, one after a `return` or `throw`, or one set on another view does not.
  A subclass declaration counts as a construction with no such block, so it fails closed
  until it is reviewed.
- An `inputType`, `rawInputType` or `keyListener` assignment, or a `setInputType`,
  `setRawInputType` or `setKeyListener` call, outside a configured editor's block turns
  a plain `TextView` into an editable field, so it fails unless it switches editing off
  (`InputType.TYPE_NULL`, `0` or `null`). Compound assignments (`+=`, `-=`) and function
  or property references (`TextView::setInputType`, `View::importantForAutofill`) count
  as assignments and fail closed.
- Every `imeOptions =` assignment or `setImeOptions(...)` call anywhere in those sources
  must keep `IME_FLAG_NO_PERSONALIZED_LEARNING` and must not mask bits out (`and`,
  `xor`, `inv()`). Every `importantForAutofill =` assignment or
  `setImportantForAutofill(...)` call must name one of the two opt-out values.
- Autofill opt-ins are rejected: `IMPORTANT_FOR_AUTOFILL_YES` or `_AUTO`, autofill
  hints (`autofillHints`, `setAutofillHints`, `AUTOFILL_HINT_*`), `AutofillManager`
  and `AutofillValue`.
- The clipboard is rejected: `ClipboardManager`, `CLIPBOARD_SERVICE`, `ClipData`,
  `ClipDescription`, `primaryClip` and `setPrimaryClip`, Compose's
  `LocalClipboard`/`LocalClipboardManager`, and running the framework's own Copy or Cut
  from app code (`onTextContextMenuItem(...)`, `android.R.id.copy`/`cut`, accessibility `ACTION_COPY`/`ACTION_CUT`, `KEYCODE_COPY`/`CUT`).
- Compose text fields (`TextField`, `OutlinedTextField`, `BasicTextField` and the
  `SecureTextField` variants, qualified or not) are rejected as unreviewed text input.
  The preview is built from Android Views; a Compose field needs its own reviewed rule.
- An import alias (`import android.widget.EditText as Box`) or a `typealias` for an
  editable text view is rejected, since a renamed editor would hide its constructions.
- XML in every non-test source set of every module is parsed. An editable text element
  (an editor tag, `<view class=...>` naming one, or any element whose `inputType` is not
  `none`, that sets `numeric`, `digits`, `capitalize` or `inputMethod`, or whose
  `editable`, `phoneNumber` or `autoText` is `true` or a resource reference) must set `android:importantForAutofill` to `no` or `noExcludeDescendants` and
  `android:imeOptions` with `flagNoPersonalizedLearning`. Any element that sets
  `android:autofillHints`, or sets `android:importantForAutofill` to `yes` or `auto`,
  is rejected. A style or theme `<item>` that sets one of those editing attributes is
  rejected outright (`editable-style`), since every TextView using it would become editable.

Comments and string literals are removed before matching, so prose that names an API is
allowed; code inside a `${...}` string template is still checked. Findings name only the
file, line and rule, never source text. An empty tree, a missing configured root, an
unscanned source set with code, or an unreadable file fails closed. Test source sets
(`test*`, `androidTest*`) are not shipped and are skipped.

This is a source check only. The IME flag is a request that a keyboard may ignore. The
clipboard rule proves only that app code never writes there: the framework's text
selection actions (Copy, Cut, Share and process-text apps) stay available on every
editor, so a user can still copy typed text themselves, and on the supported API 26-28
range other apps can read the clipboard. The guard does not inspect third-party
libraries, reflection, a release build or a device.
"""

from __future__ import annotations

import argparse
import importlib.util
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]


def _sibling(name: str):
    """Load a sibling script by its own path, so `python -I` (no script dir on sys.path) works."""
    spec = importlib.util.spec_from_file_location(name, Path(__file__).resolve().with_name(f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# Shared with the network boundary, certificate and private storage guards, so all agree on
# what counts as shipped code and shipped XML, and every XML finding names its own line.
_boundary = _sibling("check_network_boundary")
_certificates = _sibling("check_certificate_validation")
root_problems = _boundary.root_problems
source_files = _boundary.source_files
strip_code = _boundary.strip_code
shipped_xml = _certificates.shipped_xml
xml_elements = _certificates.xml_elements
ANDROID = "{http://schemas.android.com/apk/res/android}"

EDITOR_NAMES = ("EditText", "AutoCompleteTextView", "MultiAutoCompleteTextView", "SearchView",
                "TextInputEditText", "AppCompatEditText", "AppCompatAutoCompleteTextView",
                "AppCompatMultiAutoCompleteTextView", "ExtractEditText")
# A qualified name (`android.widget.EditText(`) counts; `PreviewEditText(` or
# `MyEditText(` is another class and does not.
EDITOR = re.compile(r"(?<![\w.])(?:[A-Za-z_]\w*\s*\.\s*)*(?:" + "|".join(EDITOR_NAMES) + r")\s*\(")
APPLY = re.compile(r"\s*\.\s*apply\s*\{")
LEARNING_FLAG = re.compile(r"\bIME_FLAG_NO_PERSONALIZED_LEARNING\b")
IME_ASSIGNMENT = re.compile(r"(?<![\w.])(?:\w+\s*\.\s*)*imeOptions\s*[-+*/%]?=(?!=)|\bsetImeOptions\s*\(")
AUTOFILL_ASSIGNMENT = re.compile(
    r"(?<![\w.])(?:\w+\s*\.\s*)*importantForAutofill\s*[-+*/%]?=(?!=)|\bsetImportantForAutofill\s*\(")
AUTOFILL_OPT_OUT = re.compile(
    r"^\s*(?:android\s*\.\s*view\s*\.\s*)?View\s*\.\s*IMPORTANT_FOR_AUTOFILL_NO(?:_EXCLUDE_DESCENDANTS)?\s*\)?\s*;?\s*$")
# A key listener or input type turns any TextView into an editable field, so outside a
# configured editor block these may only switch editing off.
EDITABLE_ASSIGNMENT = re.compile(
    r"(?<![\w.])(?<!\bval\s)(?<!\bvar\s)(?:\w+\s*\.\s*)*(?:inputType|rawInputType|keyListener)\s*[-+*/%]?=(?!=)|"
    r"\bset(?:Raw)?InputType\s*\(|\bsetKeyListener\s*\(")
NOT_EDITABLE = re.compile(
    r"^\s*(?:null|(?:android\s*\.\s*(?:text|view\s*\.\s*inputmethod)\s*\.\s*)?(?:InputType|EditorInfo)"
    r"\s*\.\s*TYPE_NULL|0)\s*\)?\s*;?\s*$")
# A previous line that makes the next line its body, so that line runs only sometimes.
GUARDING_LINE = re.compile(r"(?:^|[;{}])\s*(?:\}\s*)?(?:else\s+)?(?:if|for|while)\b.*\)\s*$|\b(?:else|do)\s*$|->\s*$")
EARLY_EXIT = re.compile(r"\breturn\b|\bthrow\b")
MASKING = re.compile(r"\band\b|\bxor\b|\.\s*inv\s*\(|&|\^|~|-")
CONTINUATION = re.compile(r"(?:\bor|\band|\bxor|[(,+|&^=])\s*$")

RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("clipboard", re.compile(
        r"\bClipboardManager\b|\bCLIPBOARD_SERVICE\b|\bClipData\b|\bClipDescription\b|"
        r"\b(?:set|get|has|clear)?PrimaryClip\w*\b|\bprimaryClip\w*\b|\bLocalClipboard\w*\b|"
        # The framework's own Copy/Cut action, run from app code, writes the clipboard too.
        r"\bonTextContextMenuItem\s*\(|\bandroid\s*\.\s*R\s*\.\s*id\s*\.\s*(?:copy|cut)\b|"
        r"\bACTION_(?:COPY|CUT)\b|\bKEYCODE_(?:COPY|CUT)\b")),
    ("autofill-opt-in", re.compile(
        r"\bIMPORTANT_FOR_AUTOFILL_(?:YES|AUTO)\b|\bautofillHints\b|\bsetAutofillHints\b|"
        r"\bAUTOFILL_HINT_\w+|\bAutofillManager\b|\bAutofillValue\b")),
    ("compose-text-field", re.compile(
        r"(?<![\w.])(?:[A-Za-z_]\w*\s*\.\s*)*(?:Basic|Outlined)?(?:Secure)?TextField\s*\(")),
    # A function or property reference sets the value where no assignment rule can read it.
    ("editable-text-view", re.compile(
        r"::\s*(?:set(?:Raw)?InputType|setKeyListener|inputType|rawInputType|keyListener)\b")),
    ("keyboard-learning-assignment", re.compile(r"::\s*(?:setImeOptions|imeOptions)\b")),
    ("autofill-assignment", re.compile(r"::\s*(?:setImportantForAutofill|importantForAutofill)\b")),
    # A renamed editor would hide its constructions from the editor rules below.
    ("editor-alias", re.compile(
        r"\bimport\s+(?:[A-Za-z_]\w*\s*\.\s*)*(?:" + "|".join(EDITOR_NAMES) + r")\s+as\b|"
        r"\btypealias\s+\w+(?:\s*<[^>]*>)?\s*=\s*(?:[A-Za-z_]\w*\s*\.\s*)*(?:" + "|".join(EDITOR_NAMES) + r")\b")),
)

XML_EDITOR_TAGS = frozenset(EDITOR_NAMES)
XML_OPT_OUT = frozenset({"no", "noExcludeDescendants"})
# A style or theme item that sets one of these can make every TextView using it editable.
XML_EDITABLE_ITEMS = frozenset(f"android:{name}" for name in (
    "inputType", "editable", "numeric", "digits", "phoneNumber", "autoText", "capitalize", "inputMethod"))


def _xml_editable(element) -> bool:
    """True when the element is an editor tag or its attributes make a TextView editable."""
    tag = element.tag.rsplit(".", 1)[-1]
    if tag == "view":
        tag = (element.get("class") or "").rsplit(".", 1)[-1]
    if tag in XML_EDITOR_TAGS:
        return True
    value = lambda name: element.get(f"{ANDROID}{name}")
    # A resource or theme reference (`@bool/x`, `?attr/x`) could resolve either way: fail closed.
    on = lambda name: value(name) is not None and (value(name) == "true" or value(name)[:1] in "@?")
    input_type = value("inputType")
    # Any `numeric`, `digits`, `capitalize` (even `none`) or `inputMethod` attaches a key listener.
    return ((input_type is not None and input_type.strip() != "none")
            or on("editable") or on("phoneNumber") or on("autoText")
            or any(value(name) is not None for name in ("numeric", "digits", "capitalize", "inputMethod")))


def _line(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def _statement(code: str, start: int) -> str:
    """The right-hand side from `start` to the end of its statement.

    A statement runs on while a line ends with an operator, an open bracket or a comma,
    or while brackets stay open, so `IME_ACTION_SEARCH or\\n IME_FLAG_...` is one value.
    """
    while start < len(code) and code[start] in " \t\r\n":
        start += 1
    end = start
    depth = 0
    while end < len(code):
        newline = code.find("\n", end)
        newline = len(code) if newline < 0 else newline
        line = code[end:newline]
        for ch in line:
            if ch in "([":
                depth += 1
            elif ch in ")]":
                depth -= 1
        # A `;`, or a closing bracket that ends an enclosing call or block, ends the statement.
        cut = None
        running = 0
        for index, ch in enumerate(line):
            if ch in "([":
                running += 1
            elif ch in ")]":
                running -= 1
                if running < 0:
                    cut = index
                    break
            elif ch in ";}" and running <= 0:
                cut = index
                break
        if cut is not None:
            return code[start:end + cut]
        end = newline + 1
        if newline >= len(code) or (depth <= 0 and not CONTINUATION.search(line)):
            return code[start:newline]
    return code[start:]


def _block(code: str, open_brace: int) -> str:
    """The text of the `{ ... }` block that starts at `open_brace` (comments and strings blanked)."""
    depth = 0
    for index in range(open_brace, len(code)):
        if code[index] == "{":
            depth += 1
        elif code[index] == "}":
            depth -= 1
            if depth == 0:
                return code[open_brace:index + 1]
    return code[open_brace:]


def _close_paren(code: str, open_paren: int) -> int:
    depth = 0
    for index in range(open_paren, len(code)):
        if code[index] == "(":
            depth += 1
        elif code[index] == ")":
            depth -= 1
            if depth == 0:
                return index
    return len(code) - 1


def _depth(block: str, offset: int) -> int:
    return block.count("{", 0, offset) - block.count("}", 0, offset)


def _own_receiver(code: str, match: re.Match[str]) -> bool:
    receiver = re.match(r"(?:\w+\s*\.\s*)*", match.group(0)).group(0)
    return receiver == "" or bool(re.fullmatch(r"this\s*\.\s*", receiver)) or (
        code[:match.start()].rstrip().endswith("this@") and bool(re.fullmatch(r"\w+\s*\.\s*", receiver)))


def _top_level(block: str, match: re.Match[str]) -> bool:
    """True when the match is an unconditional statement of the block, on the editor itself.

    It must sit at brace depth 1 (not inside `if { }`, `run { }` or a nested editor), start
    its line or follow `;` or `{`, not be the body of an `if`/`else`/`for`/`while`/`when`
    branch on the line before, come after no `return` or `throw` at depth 1, and set the
    editor's own property (no receiver, or `this`/`this@label`).
    """
    offset = match.start()
    text = block[offset:match.end()]
    receiver = re.match(r"(?:\w+\s*\.\s*)*", text).group(0)
    if receiver:
        # `this@apply.` arrives as a match starting at `apply.`, after `this@`.
        own = re.fullmatch(r"this\s*\.\s*", receiver) or (
            block[:offset].rstrip().endswith("this@") and re.fullmatch(r"\w+\s*\.\s*", receiver))
        if not own:
            return False
        if block[:offset].rstrip().endswith("this@"):
            offset = block.rfind("this@", 0, offset)
    if _depth(block, offset) != 1:
        return False
    for exit_ in EARLY_EXIT.finditer(block, 0, offset):
        if _depth(block, exit_.start()) == 1:
            return False
    line_start = block.rfind("\n", 0, offset) + 1
    prefix = block[line_start:offset].rstrip()
    if not (prefix == "" or prefix.endswith(";") or prefix.endswith("{")):
        return False
    if prefix == "":
        previous = block[:line_start].rstrip().rsplit("\n", 1)[-1]
        if GUARDING_LINE.search(previous):
            return False
    return True


def _editor_blocks(code: str) -> list[tuple[int, re.Match[str], int, int]]:
    """(line, match, block start, block end) for each editor construction; start is -1 with no `.apply`."""
    blocks = []
    for match in EDITOR.finditer(code):
        after = _close_paren(code, match.end() - 1) + 1
        apply = APPLY.match(code, after)
        if not apply:
            blocks.append((_line(code, match.start()), match, -1, -1))
            continue
        start = apply.end() - 1
        blocks.append((_line(code, match.start()), match, start, start + len(_block(code, start))))
    return blocks


def scan_text(text: str) -> list[tuple[int, str]]:
    code = strip_code(text)
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(code.split("\n"), start=1):
        for rule, pattern in RULES:
            if pattern.search(line):
                findings.append((number, rule))
    for match in IME_ASSIGNMENT.finditer(code):
        value = _statement(code, match.end())
        if not LEARNING_FLAG.search(value) or MASKING.search(value) or "-=" in match.group(0):
            findings.append((_line(code, match.start()), "keyboard-learning-assignment"))
    for match in AUTOFILL_ASSIGNMENT.finditer(code):
        if (not AUTOFILL_OPT_OUT.match(_statement(code, match.end()))
                or re.search(r"[-+*/%]=", match.group(0))):
            findings.append((_line(code, match.start()), "autofill-assignment"))
    blocks = _editor_blocks(code)
    for line, match, start, end in blocks:
        if start < 0:
            findings.append((line, "editor-unconfigured"))
            continue
        block = code[start:end]
        # A nested editor's own opt-outs say nothing about this one: blank it out first.
        for _, inner, inner_start, inner_end in blocks:
            if start < inner.start() < end:
                stop = inner_end if inner_start >= 0 else _close_paren(code, inner.end() - 1) + 1
                lo, hi = inner.start() - start, min(stop, end) - start
                block = block[:lo] + "".join(c if c == "\n" else " " for c in block[lo:hi]) + block[hi:]
        if not any(_top_level(block, m) and LEARNING_FLAG.search(_statement(block, m.end()))
                   and "-=" not in m.group(0) for m in IME_ASSIGNMENT.finditer(block)):
            findings.append((line, "editor-keyboard-learning"))
        if not any(_top_level(block, m) and m.group(0).rstrip().endswith(("=", "(")) and "+=" not in m.group(0)
                   and "-=" not in m.group(0) and AUTOFILL_OPT_OUT.match(_statement(block, m.end()))
                   for m in AUTOFILL_ASSIGNMENT.finditer(block)):
            findings.append((line, "editor-autofill"))
    configured = [(start, end) for _, _, start, end in blocks if start >= 0]
    for match in EDITABLE_ASSIGNMENT.finditer(code):
        # A configured editor's own statement is covered by the editor rules above; one in a
        # lambda or on another view inside that block is not.
        if any(start < match.start() < end and _depth(code[start:end], match.start() - start) == 1
               and _own_receiver(code, match) for start, end in configured):
            continue
        if not NOT_EDITABLE.match(_statement(code, match.end())):
            findings.append((_line(code, match.start()), "editable-text-view"))
    return sorted(dict.fromkeys(findings))


def scan_xml(relative: str, text: str) -> list[str]:
    try:
        elements = xml_elements(text)
    except ValueError:
        return [f"{relative}: unreadable-xml"]
    problems: list[str] = []
    for element in elements:
        if element.tag == "item" and (element.get("name") or "").strip() in XML_EDITABLE_ITEMS:
            problems.append(f"{relative}:{element.line}: editable-style")
        if element.get(f"{ANDROID}autofillHints") is not None:
            problems.append(f"{relative}:{element.attribute_line(ANDROID + 'autofillHints')}: autofill-opt-in")
        autofill = element.get(f"{ANDROID}importantForAutofill")
        if autofill is not None and autofill not in XML_OPT_OUT:
            problems.append(f"{relative}:{element.attribute_line(ANDROID + 'importantForAutofill')}: "
                            "autofill-opt-in")
        if _xml_editable(element):
            if autofill not in XML_OPT_OUT:
                problems.append(f"{relative}:{element.line}: editor-autofill")
            options = (element.get(f"{ANDROID}imeOptions") or "").split("|")
            if "flagNoPersonalizedLearning" not in (option.strip() for option in options):
                problems.append(f"{relative}:{element.line}: editor-keyboard-learning")
    return list(dict.fromkeys(problems))


def scan(root: Path) -> tuple[int, int, int, list[str]]:
    """Return (sources checked, XML files checked, editors found in source, findings)."""
    problems: list[str] = root_problems(root)
    sources = source_files(root)
    editors = 0
    for path in sources:
        relative = path.relative_to(root).as_posix()
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-source")
            continue
        editors += len(EDITOR.findall(strip_code(text)))
        for number, rule in scan_text(text):
            problems.append(f"{relative}:{number}: {rule}")
    documents = shipped_xml(root)
    for path in documents:
        relative = path.relative_to(root).as_posix()
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-xml")
            continue
        problems.extend(scan_xml(relative, text))
    return len(sources), len(documents), editors, problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    sources, documents, editors, problems = scan(args.root.resolve())
    if sources == 0 and not problems:
        print("text input privacy: no Core or Preview main sources found", file=sys.stderr)
        return 1
    if problems:
        print(f"text input privacy: {len(problems)} finding(s) in {sources} sources and "
              f"{documents} XML files", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"text input privacy: {editors} editable text view(s) opt out of autofill and keyboard "
          f"learning; no clipboard or autofill opt-in in {sources} Core and Preview main sources; "
          f"{documents} shipped XML files checked")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
