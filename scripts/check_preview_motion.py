#!/usr/bin/env python3
"""Reject app-owned motion in the synthetic Android preview source (#106, partial).

Reduced-motion users switch animations off in Android settings. The preview
currently owns no animation: it declares no animation, animator or transition
resources, no window/layout animation attributes, calls no animation APIs and
moves focused content with immediate scrolls only. This static source check
keeps it that way until motion is added together with a reviewed
reduced-motion behaviour.

It reads source and resources only. Platform-owned motion (dialog window
transitions, keyboard scrolling inside the framework ScrollView, ripples) and
installed-device behaviour with "Remove animations" enabled are outside it.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
import os
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
MAIN = Path("preview/src/main")
SOURCE_SUFFIXES = {".kt", ".java"}

# Resource directories whose only purpose is motion, with or without qualifiers.
MOTION_RESOURCE_DIRECTORY = re.compile(r"^(anim|animator|transition)(-.+)?$")

# Root elements of animated drawables and motion resources placed elsewhere.
MOTION_ELEMENT = re.compile(
    r"<\s*(animated-vector|animated-selector|animated-rotate|animated-image|animation-list|"
    r"objectAnimator|propertyValuesHolder|layoutAnimation|gridLayoutAnimation|"
    r"transitionSet|transitionManager)\b")
# Motion attributes in layouts, drawables, styles (as <item name="...">) and the manifest.
MOTION_ATTRIBUTE = re.compile(
    r"\bandroid:(animateLayoutChanges|layoutAnimation|stateListAnimator|animationCache|"
    r"enterFadeDuration|exitFadeDuration|windowAnimationStyle|"
    r"window\w*(?:Animation|Transition)\w*|activity\w*Animation|task\w*Animation|"
    r"wallpaper\w*Animation|fragment\w*Animation|inAnimation|outAnimation|flipInterval|autoStart)\b"
    r"|@(?:\*?android:)?(anim|animator|transition)/")

# Animation, transition and animated-scroll APIs. Each starts motion that the
# preview would then have to stop or shorten for reduced-motion users.
MOTION_API = re.compile(
    r"\b(ValueAnimator|ObjectAnimator|AnimatorSet|TimeAnimator|ViewPropertyAnimator|"
    r"LayoutTransition|TransitionManager|TransitionSet|AnimationUtils|AnimationSet|"
    r"AlphaAnimation|ScaleAnimation|RotateAnimation|TranslateAnimation|"
    r"AnimatedVectorDrawable|AnimatedImageDrawable|AnimationDrawable|"
    r"SpringAnimation|FlingAnimation|Choreographer|ActivityOptions|"
    r"overridePendingTransition|overrideActivityTransition|setLayoutTransition|"
    r"startAnimation|postOnAnimation|postOnAnimationDelayed|setWindowAnimations|"
    r"smoothScrollTo|smoothScrollBy|smoothScrollToPosition|fullScroll|pageScroll|arrowScroll|fling|"
    r"Scroller|OverScroller|ViewAnimator|ViewFlipper|ViewSwitcher|TextSwitcher|ImageSwitcher|"
    r"setInAnimation|setOutAnimation|setCustomAnimations|setTransition|setTransitionStyle)\b"
    r"|\banimate\s*\("
    r"|\bR\.(anim|animator|transition)\."
    r"|\bandroid\.(animation|transition|view\.animation)\.")

# Bringing a view into its scrolling parent must not ask for an animated scroll.
IMMEDIATE_SCROLL_CALL = re.compile(r"\b(requestRectangleOnScreen|requestChildRectangleOnScreen)\s*\(")
IMMEDIATE_ARGUMENTS = {"requestRectangleOnScreen": 2, "requestChildRectangleOnScreen": 3}
IMMEDIATE_TRUE = re.compile(r"(?:immediate\s*=\s*)?true")


@dataclass(frozen=True)
class Finding:
    code: str
    path: str
    line: int

    def __str__(self) -> str:
        return f"{self.code} {self.path}:{self.line}"


def strip_source(text: str, templates: bool = False) -> str:
    """Blank comments and string contents, keeping offsets and line breaks.

    With templates (Kotlin), the code inside a "${...}" template expression is
    kept, because it runs; only the literal text around it is blanked.
    """
    out = list(text)
    length = len(text)

    def blank(start: int, end: int) -> None:
        for position in range(start, end):
            if out[position] != "\n":
                out[position] = " "

    def skip_template(index: int) -> int:
        """Keep the expression after "${" at index; return the offset after its "}"."""
        depth = 1
        while index < length and depth:
            if text.startswith(("//", "/*"), index):
                index = skip_comment(index)
            elif text.startswith('"""', index) or text[index] in "\"'":
                index = skip_literal(index)
            elif text[index] == "{":
                depth, index = depth + 1, index + 1
            elif text[index] == "}":
                depth, index = depth - 1, index + 1
            else:
                index += 1
        return index

    def skip_literal(index: int) -> int:
        """Blank the string or character literal opening at index; return the offset after it."""
        raw = text.startswith('"""', index)
        quote = text[index]
        segment = index = index + (3 if raw else 1)
        while index < length:
            if raw and text.startswith('"""', index):
                blank(segment, index)
                return index + 3
            if not raw and text[index] in (quote, "\n"):
                blank(segment, index)
                return index + 1
            if templates and quote == '"' and text.startswith("${", index):
                blank(segment, index)
                index = segment = skip_template(index + 2)
            elif not raw and text[index] == "\\":
                index += 2
            else:
                index += 1
        blank(segment, min(index, length))
        return length

    def skip_comment(index: int) -> int:
        """Blank a comment in ordinary code or a Kotlin template expression."""
        if text.startswith("//", index):
            end = text.find("\n", index)
            end = length if end < 0 else end
        else:
            # Kotlin block comments nest; Java ones do not contain "/*" in practice.
            depth, end = 1, index + 2
            while end < length and depth:
                if text.startswith("/*", end):
                    depth, end = depth + 1, end + 2
                elif text.startswith("*/", end):
                    depth, end = depth - 1, end + 2
                else:
                    end += 1
        blank(index, end)
        return end

    index = 0
    while index < length:
        if text.startswith(("//", "/*"), index):
            index = skip_comment(index)
        elif text.startswith('"""', index) or text[index] in "\"'":
            index = skip_literal(index)
        else:
            index += 1
    return "".join(out)


def strip_xml(text: str) -> str:
    return re.sub(r"<!--.*?-->", lambda match: re.sub(r"[^\n]", " ", match.group(0)), text, flags=re.S)


def line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def call_arguments(code: str, open_paren: int) -> list[str] | None:
    """Top-level arguments of the call whose "(" is at open_paren, or None if unbalanced."""
    depth, start, arguments = 0, open_paren + 1, []
    for position in range(open_paren, len(code)):
        character = code[position]
        if character in "([{":
            depth += 1
        elif character in ")]}":
            depth -= 1
            if depth == 0:
                arguments.append(code[start:position].strip())
                if arguments and arguments[-1] == "":
                    arguments.pop()  # Kotlin allows a trailing comma.
                return arguments
        elif character == "," and depth == 1:
            arguments.append(code[start:position].strip())
            start = position + 1
    return None


def check_source(relative: str, text: str) -> tuple[list[Finding], int]:
    code = strip_source(text, templates=relative.endswith(".kt"))
    findings = [Finding("MOTION_API", relative, line_of(code, match.start())) for match in MOTION_API.finditer(code)]
    immediate = 0
    for match in IMMEDIATE_SCROLL_CALL.finditer(code):
        arguments = call_arguments(code, match.end() - 1)
        expected = IMMEDIATE_ARGUMENTS[match.group(1)]
        if arguments is None or len(arguments) != expected or not IMMEDIATE_TRUE.fullmatch(arguments[-1]):
            findings.append(Finding("ANIMATED_SCROLL_REQUEST", relative, line_of(code, match.start())))
        else:
            immediate += 1
    # Two patterns can match one line; report each code at a line once.
    return list(dict.fromkeys(findings)), immediate


def check_xml(relative: str, text: str) -> list[Finding]:
    markup = strip_xml(text)
    findings = [Finding("MOTION_ATTRIBUTE", relative, line_of(markup, match.start()))
                for match in MOTION_ATTRIBUTE.finditer(markup)]
    findings += [Finding("MOTION_ELEMENT", relative, line_of(markup, match.start()))
                 for match in MOTION_ELEMENT.finditer(markup)]
    return list(dict.fromkeys(findings))


@dataclass(frozen=True)
class Report:
    files: int
    immediate_scrolls: int
    findings: tuple[Finding, ...]


def inspect(root: Path) -> Report:
    main = root / MAIN
    if not main.is_dir() or main.is_symlink():
        raise SystemExit("PREVIEW_SOURCE_MISSING")
    findings: list[Finding] = []
    files = immediate = 0
    resources = main / "res"
    if resources.is_dir():
        for directory in sorted(resources.iterdir()):
            if directory.is_dir() and MOTION_RESOURCE_DIRECTORY.match(directory.name):
                findings.append(Finding("MOTION_RESOURCE_DIRECTORY", directory.relative_to(root).as_posix(), 0))
    paths: list[Path] = []
    for directory, subdirectories, names in os.walk(main, followlinks=False):
        base = Path(directory)
        # A symlinked directory is listed here but never entered; report it like a file link.
        paths += [base / name for name in subdirectories if (base / name).is_symlink()]
        paths += [base / name for name in names]
    for path in sorted(paths):
        relative = path.relative_to(root).as_posix()
        if path.is_symlink():
            findings.append(Finding("SYMLINK_NOT_INSPECTED", relative, 0))
            continue
        if not path.is_file():
            continue
        if path.suffix in SOURCE_SUFFIXES:
            files += 1
            source_findings, count = check_source(relative, path.read_text(encoding="utf-8"))
            findings += source_findings
            immediate += count
        elif path.suffix == ".xml":
            files += 1
            findings += check_xml(relative, path.read_text(encoding="utf-8"))
    return Report(files, immediate, tuple(findings))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    report = inspect(parser.parse_args(argv).root.resolve())
    if report.files == 0:
        print("NO_PREVIEW_SOURCE_INSPECTED", file=sys.stderr)
        return 1
    if report.findings:
        for finding in report.findings:
            print(finding, file=sys.stderr)
        print(f"FAIL: {len(report.findings)} app-owned motion finding(s) in the synthetic preview", file=sys.stderr)
        return 1
    print(f"PASS: {report.files} preview source/resource files declare no app-owned motion; "
          f"{report.immediate_scrolls} focus scroll request(s) are immediate. "
          "Static source check only; no installed-device or platform-motion claim.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
