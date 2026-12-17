#!/usr/bin/env python3
"""Keep outgoing links and intents inside the reviewed adapters (part of #89).

The preview hands work to another app in exactly three places, each behind an explicit,
one-use user action (docs/NAVIGATION_BOUNDARY.md, docs/LOCAL_DIAGNOSTICS.md):

- `LocalHelp` and `CatalogSourceNavigation` open a confirmed HTTPS link that
  `ExternalLinkPolicy` admitted, as a fresh `ACTION_VIEW` Intent with
  `CATEGORY_BROWSABLE` and nothing else: no extras, ClipData, selector, package,
  component, flags or URI grant.
- `LocalDiagnostics` offers the reviewed plain-text report through the system chooser,
  as an `ACTION_SEND` of `text/plain` with only `EXTRA_TEXT`.

The app ships no WebView, Custom Tab, broadcast or PendingIntent. One extra
`startActivity` elsewhere, an `Intent` parsed from text, a `Uri.parse` of an unchecked
string or a WebView with a JavaScript bridge would open a path for a hostile URL or a
private value to leave the app, and every happy-path test would still pass. This guard
keeps the three adapters the only exits:

- Everywhere in `core/src/main` and `preview/src/main` (Kotlin, Java, `.kts`): no
  WebView or JavaScript bridge (`webview`), no Custom Tab or Trusted Web Activity
  (`custom-tab`), no broadcast send or receiver (`broadcast`), no PendingIntent
  (`pending-intent`), no Intent parsed from a string (`intent-from-text`), and no
  Android `Uri` built from text, a file or a content id (`uri-from-text`), no renamed
  import or type alias of a platform class (`import-alias`), and no Intent from a
  factory, a copy or a package's launch Intent (`intent-construct`). The one allowed
  `Uri` form is `Uri.parse(<candidate>.link.uri.toString())` inside a browser adapter,
  the admitted `ExternalLinkPolicy` link.
- Outside the three adapters: no activity, service or chooser launch
  (`component-launch`) and no Intent built at all (`intent-construct`).
- Inside the adapters: one launch, the constructor's `launch` default, called only with
  the adapter's own Intent, whose name is used only where it is built in the reviewed
  form and where it is launched, inside that declaration's block, and no scope function on
  the Activity or a Context; nothing takes, casts or checks an Intent from outside
  (`intent-pass-through`), so an adapter cannot become a pass-through launcher. And no
  code copies an Intent or reads one out of another (`clone()`, `getParcelable*<Intent>`,
  `Intent::class`), so there is no handed Intent to pass.
- Inside the adapters: no payload beyond the reviewed one (`outbound-payload`): no
  extras of any kind, package, component, class name, selector, ClipData, flags, data,
  action, extra category, URI grant or other send action. A browser adapter's every
  `Intent(...)` is `Intent(Intent.ACTION_VIEW, <admitted link>)` written in place; the
  diagnostics adapter's is `Intent(Intent.ACTION_SEND)`. And
  each adapter keeps its contract (`adapter-contract`): a browser adapter names
  `ExternalLinkPolicy`, `LinkDecision.Candidate` and `CATEGORY_BROWSABLE` for each
  `ACTION_VIEW`; the diagnostics adapter sends `ACTION_SEND` of `text/plain` with
  `EXTRA_TEXT` and never `ACTION_VIEW`. A listed adapter that no longer exists fails
  (`missing-adapter`), so the list cannot outlive its files.

Comments and string literals are removed before matching (the shared stripper in
`check_network_boundary.py`); code inside a `${...}` template is still checked.
Findings name only the file, line and rule, never source text. An empty tree, a missing
configured root, another source set with code, or an unreadable file fails closed. Test
source sets are not shipped and are skipped.

This is a source check. It does not inspect third-party libraries, reflection, the
packaged manifest (`check_preview_policy.py` holds that to an exact allowlist), a
release build or a device, and it cannot prove that a variable passed to `Uri.parse`
came from the policy rather than from another object with the same shape. The
paused-looper Activity tests cover the adapters' actual dispatch.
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


# The same comment/string stripper, source roots and unscanned-module check as the
# network boundary and certificate guards, so the guards agree on what is shipped code.
_boundary = _sibling("check_network_boundary")
SOURCE_ROOTS = _boundary.SOURCE_ROOTS
root_problems = _boundary.root_problems
source_files = _boundary.source_files
strip_code = _boundary.strip_code

PREVIEW = "preview/src/main/kotlin/ai/pickyour/android/preview"
BROWSER_ADAPTERS = (f"{PREVIEW}/LocalHelp.kt", f"{PREVIEW}/CatalogSourceNavigation.kt")
SHARE_ADAPTERS = (f"{PREVIEW}/LocalDiagnostics.kt",)
ADAPTERS = BROWSER_ADAPTERS + SHARE_ADAPTERS

RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("webview", re.compile(
        r"\bandroid\s*\.\s*webkit\b|\bandroidx\s*\.\s*webkit\b|"
        r"\bWeb(?:View(?:Client|Compat|Feature|AssetLoader)?|ChromeClient|Settings(?:Compat)?|"
        r"MessagePort|ResourceRequest)\b|"
        r"\baddJavascriptInterface\b|\bevaluateJavascript\b|\bloadDataWithBaseURL\b|"
        r"\b(?:set)?[jJ]avaScriptEnabled\b|\bloadUrl\b")),
    ("custom-tab", re.compile(
        r"\bandroidx\s*\.\s*browser\b|\bCustomTabs\w*\b|\bTrustedWebActivity\w*\b|\blaunchUrl\b")),
    ("broadcast", re.compile(
        r"\b(?:un)?registerReceiver\b|"
        r"\bsend(?:Sticky)?(?:Ordered)?Broadcast(?:AsUser|WithMultiplePermissions|Sync)?\b|"
        r"\bBroadcastReceiver\b|\bLocalBroadcastManager\b")),
    ("pending-intent", re.compile(r"\bPendingIntent(?:Compat)?\b")),
    ("intent-from-text", re.compile(
        r"\bIntent\s*\.\s*(?:parseUri|getIntent(?:Old)?)\b|\bIntent\s*::\s*parseUri\b|"
        r"\bURI_(?:INTENT|ANDROID_APP)_SCHEME\b")),
    ("uri-from-text", re.compile(
        r"\bUri\s*(?:\.|::)\s*(?:parse|fromParts|fromFile|withAppendedPath|Builder)\b|"
        r"(?:\.|::)\s*toUri\b|\bbuildUpon\b|\bFileProvider\b|\bContentUris\b|\bDocumentsContract\b")),
    # The name-based rules read `Uri`, `Intent` and `Context` by name, so a renamed import
    # or a type alias of a platform class would hide a call from them.
    ("import-alias", re.compile(
        r"^\s*import\s+(?:android|androidx|java\s*\.\s*net)\s*\.[\w.\s]*\bas\s+\w+|"
        r"\btypealias\s+\w+(?:\s*<[^>]*>)?\s*=\s*(?:(?:android|androidx)\s*\.|"
        r"(?:Uri|Intent|Context|Activity|ComponentName|PendingIntent|WebView)\b)")),
    # An Intent that is not built with `Intent(...)`: a package's launch Intent, a copy, a
    # constructor reference or a factory.
    ("intent-construct", re.compile(
        r"\bget(?:Launch|LeanbackLaunch)IntentForPackage\b|\bcloneFilter\b|::\s*Intent\b|"
        r"\bIntent\s*\.\s*make\w+\b|\bIntent\s*::\s*class\b|\bclone\s*\(\s*\)|"
        r"\bgetParcelable\w*\s*<\s*(?:android\s*\.\s*content\s*\.\s*)?Intent\b")),
)

LAUNCH = re.compile(
    r"\bstart(?:Activity|Activities|ActivityForResult|ActivityIfNeeded|NextMatchingActivity|"
    r"IntentSender(?:ForResult)?|Service|ForegroundService|Chooser)\b|\bbindService\b|"
    r"\bnavigateUpTo\b|\bregisterForActivityResult\b|\bActivityResultContracts?\b|"
    r"\bcreateChooser\b|\bShareCompat\b")

# Anything an adapter could add to an outgoing Intent beyond its reviewed payload. A bare
# `data =`/`type =` inside `apply { }` counts too; local `val`/`var` declarations do not.
PAYLOAD = re.compile(
    r"\bput\w*Extras?\b|\breplaceExtras\b|\bfillIn\b|"
    r"\bset(?:Package|Component|ClassName|Selector|ClipData|Flags|Data|DataAndType|"
    r"DataAndNormalize|TypeAndNormalize|Type|Identifier|Action)\s*\(|\baddFlags\b|"
    r"(?:\.\s*|(?<![\w.])(?<!val )(?<!var ))"
    r"(?:`package`|component|selector|clipData|flags|data|type|identifier|action)\s*=(?!=)|"
    r"\bComponentName\b|\bmake(?:MainActivity|MainSelectorActivity|RestartActivityTask)\b|"
    r"\baddCategory\s*\((?!\s*Intent\s*\.\s*CATEGORY_BROWSABLE\s*\))|\b(?:get|remove)?[cC]ategories\b|"
    r"\bremoveCategory\b|\bFLAG_GRANT_\w+|\bgrantUriPermission\b|\bClipData\b|\bEXTRA_(?!TEXT\b)\w+|"
    r"\bACTION_(?:SEND(?:TO|_MULTIPLE)?|EDIT|INSERT|DIAL|CALL|WEB_SEARCH)\b")
# Every Intent an adapter builds starts from its one reviewed action, never a string or a
# component: `Intent(Intent.ACTION_VIEW, ...)` in a browser adapter, `Intent(Intent.ACTION_SEND)`
# in the diagnostics adapter.
CONSTRUCTOR = re.compile(r"\bIntent\s*\(")
# Outside the adapters no Intent is built at all (PreviewActivity only reads its own).
OUTSIDE = (("component-launch", LAUNCH), ("intent-construct", CONSTRUCTOR))

# The one launch an adapter makes: its constructor's default `launch`, which tests replace.
# Every call of it passes the adapter's own Intent (`intent` in a browser adapter, the
# chooser over `send` in the diagnostics adapter), and nothing in an adapter takes an
# Intent from outside, so an adapter cannot become a pass-through launcher.
REVIEWED_LAUNCH = re.compile(
    r"\bprivate\s+val\s+launch\s*:\s*\(\s*Intent\s*\)\s*->\s*Unit\s*=\s*"
    r"\{\s*activity\s*\.\s*startActivity\s*\(\s*it\s*\)\s*\}")
REVIEWED_CHOOSER = re.compile(r"\blaunch\s*\(\s*Intent\s*\.\s*createChooser\s*\(\s*send\s*,")
LAUNCH_CALL = re.compile(r"\blaunch\s*\(")
LAUNCH_ARGUMENT = {"browser": re.compile(r"\s*intent\s*\)"),
                   "share": re.compile(r"\s*Intent\s*\.\s*createChooser\s*\(\s*send\s*,")}
_INTENT = r"(?:android\s*\.\s*content\s*\.\s*)?Intent\b"
PASS_THROUGH = re.compile(
    rf":\s*{_INTENT}|\(\s*{_INTENT}\s*\??\s*\)|\b{_INTENT}\s*\??\s*\)\s*->|<\s*{_INTENT}|->\s*{_INTENT}|"
    rf"\bas\s*\??\s*{_INTENT}|\bis\s+{_INTENT}|"
    r"\.\s*intent\b|\bgetIntent\s*\(|\bonNewIntent\b|"
    # A scope function on the Activity or a Context: inside one, a bare `intent` is the
    # Activity's own incoming Intent.
    r"\b(?:activity|context)\s*\??\s*\.\s*(?:run|apply|let|also|takeIf|takeUnless|runCatching|use)\b|"
    r"\bwith\s*\(\s*(?:activity|context)\b")
# Where the one Intent an adapter launches comes from: a browser adapter's `intent` is
# only ever declared as `val intent = Intent(Intent.ACTION_VIEW, <admitted link>)` and
# only ever read by `launch(intent)`; the diagnostics adapter's `send` is only
# `val send = Intent(Intent.ACTION_SEND)` and only read by `Intent.createChooser(send, ...)`.
# Any other use of either name (a cast, a parameter, a property, a reassignment, a
# shadowing declaration) is a finding, so the origin is checked, not the type spelling.
ORIGIN = {"browser": ("intent", None,
                      re.compile(r"\blaunch\s*\(\s*$")),
          "share": ("send", re.compile(r"\s*=\s*Intent\s*\(\s*Intent\s*\.\s*ACTION_SEND\s*\)"),
                    re.compile(r"\bIntent\s*\.\s*createChooser\s*\(\s*$"))}

# The admitted link, as both browser adapters write it.
ADMITTED_URI = re.compile(
    r"\bUri\s*\.\s*parse\s*\(\s*[A-Za-z_]\w*\s*\.\s*link\s*\.\s*uri\s*\.\s*toString\s*\(\s*\)\s*\)")
# The browser Intent's data is that link itself, written in place, never a variable or
# another Uri: `Intent(Intent.ACTION_VIEW, <admitted>[.normalizeScheme()])`.
VIEW_INTENT = re.compile(
    r"\s*Intent\s*\.\s*ACTION_VIEW\s*,\s*" + ADMITTED_URI.pattern +
    r"(?:\s*\.\s*normalizeScheme\s*\(\s*\))?\s*\)")
# The diagnostics adapter's reviewed payload: one plain-text type and the report text.
SHARE_PAYLOAD = re.compile(
    r"(?<![\w.])(?<!val )(?<!var )type\s*=(?!=)|\bputExtra\s*\(\s*Intent\s*\.\s*EXTRA_TEXT\s*,|"
    r"\bACTION_SEND\b")
VIEW = re.compile(r"\bIntent\s*\.\s*ACTION_VIEW\b")
BROWSABLE = re.compile(r"\bIntent\s*\.\s*CATEGORY_BROWSABLE\b")
# A share Intent carries no category at all.
CATEGORY = re.compile(r"\baddCategory\b")


def blank(text: str, pattern: re.Pattern[str]) -> str:
    """Replace each match with spaces, keeping offsets and newlines."""
    return pattern.sub(lambda m: re.sub(r"[^\n]", " ", m.group(0)), text)


def line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def first_line(text: str, pattern: re.Pattern[str]) -> int:
    match = pattern.search(text)
    return line_of(text, match.start()) if match else 1


def line_findings(text: str, rules: tuple[tuple[str, re.Pattern[str]], ...]) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(text.split("\n"), start=1):
        for rule, pattern in rules:
            if pattern.search(line):
                findings.append((number, rule))
    return findings


def adapter_contract(relative: str, code: str, raw: str) -> list[int]:
    """Lines where an adapter breaks its reviewed shape (empty when it holds)."""
    if relative in BROWSER_ADAPTERS:
        views = len(VIEW.findall(code))
        broken = (views == 0 or len(BROWSABLE.findall(code)) < views or
                  not re.search(r"\bExternalLinkPolicy\b", code) or
                  not re.search(r"\bLinkDecision\s*\.\s*Candidate\b", code))
        return [first_line(code, VIEW)] if broken else []
    problems: list[int] = []
    if VIEW.search(code):
        problems.append(first_line(code, VIEW))
    # The MIME type is a string, so read it from the raw text, but only where the `type`
    # assignment itself is code: a comment that quotes the literal does not count.
    types = [m.group(1) for m in
             re.finditer(r"(?<![\w.])(?<!val )(?<!var )type\s*=(?!=)\s*\"([^\"\n]*)\"", raw)
             if code.startswith("type", m.start())]
    if (not re.search(r"\bIntent\s*\.\s*ACTION_SEND\b", code) or
            not re.search(r"\bIntent\s*\.\s*EXTRA_TEXT\b", code) or types != ["text/plain"] or
            len(re.findall(r"(?<![\w.])(?<!val )(?<!var )type\s*=(?!=)", code)) != 1):
        problems.append(first_line(code, re.compile(r"\bACTION_SEND\b")))
    return problems


def unmatched(code: str, call: re.Pattern[str], expected: re.Pattern[str]) -> list[int]:
    """Lines of each `call` in an adapter that is not followed by its reviewed arguments."""
    return [line_of(code, m.start()) for m in call.finditer(code) if not expected.match(code, m.end())]


def adapter_findings(code: str, kind: str) -> list[tuple[int, str]]:
    """Launch, pass-through and Intent-shape findings shared by every adapter."""
    reviewed = blank(code, REVIEWED_LAUNCH)
    if kind == "share":
        reviewed = blank(reviewed, REVIEWED_CHOOSER)
    findings = line_findings(reviewed, (("component-launch", LAUNCH), ("intent-pass-through", PASS_THROUGH)))
    findings.extend((n, "intent-pass-through") for n in unmatched(code, LAUNCH_CALL, LAUNCH_ARGUMENT[kind]))
    constructor = VIEW_INTENT if kind == "browser" else re.compile(r"\s*Intent\s*\.\s*ACTION_SEND\s*\)")
    findings.extend((n, "outbound-payload") for n in unmatched(code, CONSTRUCTOR, constructor))
    findings.extend((n, "intent-pass-through") for n in stray_origins(code, kind))
    return findings


def stray_origins(code: str, kind: str) -> list[int]:
    """Lines where the adapter's launched Intent name is used other than as reviewed."""
    name, declared, read = ORIGIN[kind]
    if declared is None:
        declared = re.compile(r"\s*=\s*Intent\s*\(" + VIEW_INTENT.pattern)
    lines: list[int] = []
    declarations: list[int] = []
    for match in re.finditer(rf"\b{name}\b", code):
        before = code[:match.start()]
        if re.search(r"\bval\s+$", before) and declared.match(code, match.end()):
            declarations.append(match.start())
            continue
        is_read = (read.search(before) is not None and
                   re.match(r"\s*[,)]" if kind == "share" else r"\s*\)", code[match.end():]) is not None)
        # A read counts only inside the block of the reviewed declaration before it, where
        # the local `val` shadows any receiver's member of the same name (an Activity's
        # `intent` inside `activity.run { }`, for one).
        if not (is_read and declarations and local_to_one_function(code, declarations[-1], match.start())):
            lines.append(line_of(code, match.start()))
    return lines


FUN = re.compile(r"\bfun\b")


def local_to_one_function(code: str, declaration: int, read: int) -> bool:
    """True when the declaration is a local `val` in a function body and the read is in its block.

    A class-level `val` is visible in every member, where a receiver scope (`with(x)`,
    `x.run { }`, an `Activity.() -> Unit` extension) would win over it, so it does not
    count; nor does a read past another `fun`, which starts a body of its own.
    """
    if FUN.search(code, declaration, read):
        return False
    enclosing = [m.start() for m in FUN.finditer(code, 0, declaration)
                 if in_scope(code, m.start(), declaration) and code.count("{", m.start(), declaration) >
                 code.count("}", m.start(), declaration)]
    return bool(enclosing) and in_scope(code, declaration, read)


def in_scope(code: str, declaration: int, read: int) -> bool:
    """True when `read` is still inside the `{ }` block that holds `declaration`."""
    depth = 0
    for char in code[declaration:read]:
        depth += {"{": 1, "}": -1}.get(char, 0)
        if depth < 0:
            return False
    return True


def scan_source(relative: str, raw: str) -> list[tuple[int, str]]:
    code = strip_code(raw)
    findings: list[tuple[int, str]] = []
    if relative in BROWSER_ADAPTERS:
        findings.extend(line_findings(blank(code, ADMITTED_URI), RULES))
        findings.extend(line_findings(code, (("outbound-payload", PAYLOAD),)))
        findings.extend(adapter_findings(code, "browser"))
    elif relative in SHARE_ADAPTERS:
        findings.extend(line_findings(code, RULES))
        findings.extend(line_findings(blank(code, SHARE_PAYLOAD),
                                      (("outbound-payload", PAYLOAD), ("outbound-payload", CATEGORY))))
        findings.extend(adapter_findings(code, "share"))
    else:
        findings.extend(line_findings(code, RULES + OUTSIDE))
    if relative in ADAPTERS:
        findings.extend((number, "adapter-contract") for number in adapter_contract(relative, code, raw))
    # dict.fromkeys keeps order and drops repeats of one finding on one line.
    return sorted(dict.fromkeys(findings))


def scan(root: Path) -> tuple[int, list[str]]:
    """Return (sources checked, findings)."""
    problems: list[str] = root_problems(root)
    problems.extend(f"{relative}: missing-adapter" for relative in ADAPTERS
                    if not (root / relative).is_file())
    sources = source_files(root)
    for path in sources:
        relative = path.relative_to(root).as_posix()
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-source")
            continue
        problems.extend(f"{relative}:{number}: {rule}" for number, rule in scan_source(relative, text))
    return len(sources), problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    sources, problems = scan(args.root.resolve())
    if sources == 0 and not problems:
        print("outgoing navigation: no Core or Preview main sources found", file=sys.stderr)
        return 1
    if problems:
        print(f"outgoing navigation: {len(problems)} finding(s) in {sources} sources", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"outgoing navigation: {sources} Core and Preview main sources leave the app only "
          f"through {len(ADAPTERS)} reviewed adapters; no WebView, Custom Tab, broadcast or "
          "PendingIntent")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
