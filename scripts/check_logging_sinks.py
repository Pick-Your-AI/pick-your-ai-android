#!/usr/bin/env python3
"""Reject logging sinks in shipped Core and Preview sources (part of #89).

The preview has no logging path today. Diagnostics leave the app only through the
reviewed, consented report in docs/LOCAL_DIAGNOSTICS.md. A single `Log.d`, `println`
or `printStackTrace` could copy private draft content, workload text, share capabilities
or exception detail into logcat or a crash report, where any attached tool can read it.
This guard keeps that true by rejecting every call or import of a known logging sink
in `core/src/main` and `preview/src/main`. Test sources are not shipped and are not checked.

Comments and string literals are removed before matching, so prose that mentions a sink
is allowed. Findings name only the file, line and rule; source text is never echoed.
The check proves only that these sinks are absent from source. It does not inspect
third-party libraries, the platform, release builds or a device log.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCE_ROOTS = ("core/src/main", "preview/src/main")
SUFFIXES = (".kt", ".kts", ".java")

RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("android-log", re.compile(r"\bandroid\s*\.\s*util\s*\.\s*Log\b|(?<![\w.])Log\s*\.\s*(?:v|d|i|w|e|wtf|println|isLoggable)\s*\(")),
    ("stdout-print", re.compile(r"(?<![\w.])(?:kotlin\s*\.\s*io\s*\.\s*)?print(?:ln)?\s*\(")),
    ("system-stream", re.compile(r"\bSystem\s*\.\s*(?:out|err)\b")),
    ("print-stack-trace", re.compile(r"\.\s*printStackTrace\s*\(")),
    ("logging-framework", re.compile(
        r"\b(?:java\s*\.\s*util\s*\.\s*logging|org\s*\.\s*slf4j|timber\s*\.\s*log|"
        r"org\s*\.\s*apache\s*\.\s*logging|ch\s*\.\s*qos\s*\.\s*logback|mu\s*\.\s*KotlinLogging|"
        r"io\s*\.\s*github\s*\.\s*oshai\s*\.\s*kotlinlogging)\b")),
)


def strip_code(text: str) -> str:
    """Blank comments and string/char literals, keeping newlines so line numbers hold.

    Kotlin block comments nest. Raw strings (\"\"\"...\"\"\") and escaped quotes are
    handled. Template expressions inside strings are blanked with the string; a sink
    hidden in a template is rare and would still need its import, which is checked.
    """
    out: list[str] = []
    i, n, depth = 0, len(text), 0

    def blank(segment: str) -> str:
        return "".join("\n" if ch == "\n" else " " for ch in segment)

    while i < n:
        if depth:
            if text.startswith("/*", i):
                depth += 1
                out.append("  ")
                i += 2
            elif text.startswith("*/", i):
                depth -= 1
                out.append("  ")
                i += 2
            else:
                out.append(blank(text[i]))
                i += 1
            continue
        if text.startswith("//", i):
            end = text.find("\n", i)
            end = n if end < 0 else end
            out.append(blank(text[i:end]))
            i = end
        elif text.startswith("/*", i):
            depth = 1
            out.append("  ")
            i += 2
        elif text.startswith('"""', i):
            end = text.find('"""', i + 3)
            end = n if end < 0 else end + 3
            while end < n and text[end] == '"':
                end += 1
            out.append(blank(text[i:end]))
            i = end
        elif text[i] in "\"'":
            quote, j = text[i], i + 1
            while j < n and text[j] != quote and text[j] != "\n":
                j += 2 if text[j] == "\\" else 1
            end = min(j + 1, n)
            out.append(blank(text[i:end]))
            i = end
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


def scan_text(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(strip_code(text).split("\n"), start=1):
        for rule, pattern in RULES:
            if pattern.search(line):
                findings.append((number, rule))
    return findings


def source_files(root: Path) -> list[Path]:
    files: list[Path] = []
    for relative in SOURCE_ROOTS:
        base = root / relative
        if base.is_dir():
            files.extend(p for p in base.rglob("*") if p.is_file() and p.suffix in SUFFIXES)
    return sorted(files)


def scan(root: Path) -> tuple[int, list[str]]:
    files = source_files(root)
    problems: list[str] = []
    for path in files:
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{path.relative_to(root).as_posix()}: unreadable-source")
            continue
        for number, rule in scan_text(text):
            problems.append(f"{path.relative_to(root).as_posix()}:{number}: {rule}")
    return len(files), problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    count, problems = scan(args.root.resolve())
    if count == 0:
        print("logging sinks: no Core or Preview main sources found", file=sys.stderr)
        return 1
    if problems:
        print(f"logging sinks: {len(problems)} finding(s) in {count} source files", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"logging sinks: none in {count} Core and Preview main sources")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
