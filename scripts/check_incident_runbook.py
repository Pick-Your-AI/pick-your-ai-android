#!/usr/bin/env python3
"""Pin the Android incident/restore runbook's citations to the lines they name in this tree.

Stdlib only, Python 3.12. The checker verifies that every file:line citation the
runbook makes resolves in this tree, that every claimed count is recomputed from the
cited source line with its label (label-with-value, so a bare number satisfied by
another number on the same line cannot pass), that every value the runbook states in
prose for a pinned label matches that label's cited source line, that the runbook
cites only approved files, and that the required sections are present. It prints
"rows checked: N" and PASS/FAIL, exiting 0 on pass and 1 on any failure.

It reads the tree it runs in and nothing else: it does not consult git, so it cannot
tell whether the tree is the baseline commit the runbook records, and it does not
claim to. Nor is it wired into CI; run it by hand (or its suite in scripts/tests).
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RUNBOOK = ROOT / "docs" / "INCIDENT_AND_RESTORE_RUNBOOKS.md"

# The baseline commit every citation is measured at.
BASELINE = "c948b709163d25cd4b42e8a562ab9be6ada50409"

# Count distinct resolved spans, including relative citations. Aliases and
# repeated occurrences of the same span cannot fill a missing citation.
MIN_CITATIONS = 28

# label-with-value rows: (file, line, label, value). The cited source line must
# contain the label bound to the value (label\s*=\s*value with a digit/underscore
# boundary), so a wrong value or a bare-number collision is caught.
LABEL_VALUE_ROWS = [
    ("preview/build.gradle.kts", 20, "versionCode", "1"),
    ("preview/build.gradle.kts", 18, "minSdk", "26"),
    ("preview/build.gradle.kts", 15, "compileSdk", "35"),
    ("preview/build.gradle.kts", 19, "targetSdk", "35"),
    ("core/src/main/kotlin/ai/pickyour/core/configuration/ClientEnvironmentAdmission.kt", 24, "applicationVersionCode", "1"),
    ("core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt", 291, "MAX_BYTES", "1_048_576"),
    ("core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt", 292, "MAX_HISTORY", "128"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 88, "MAX_BYTES", "1_048_576"),
]

# qualitative rows: (file, line, required_substring). The cited source line must
# contain the substring.
QUALITATIVE_ROWS = [
    ("preview/build.gradle.kts", 34, "withBuildType"),
    ("preview/build.gradle.kts", 9, "real-data configuration is unavailable"),
    ("core/src/main/kotlin/ai/pickyour/core/configuration/ClientEnvironmentAdmission.kt", 62, "REAL_ENVIRONMENT_UNCONFIGURED"),
    ("core/src/main/kotlin/ai/pickyour/core/configuration/ClientEnvironmentAdmission.kt", 80, "applicationVersionCode != accepted.applicationVersionCode"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 18, "FrozenRolloutStrategy"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 19, "CANARY"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 23, "ROLLED_BACK"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 26, "not verified authority"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 37, "without report lookup, approval verification or deployment behavior"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 53, "rollbackArtifactUri"),
    ("core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt", 74, "No URI is opened, reference resolved, approval authenticated or operation requested"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 27, "never its active pointer or a latest-version match"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 61, "HASH_MISMATCH"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 70, "UNSUPPORTED_SCHEMA"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 80, "EXACT_VERSION_MISSING"),
    ("preview/src/main/kotlin/ai/pickyour/android/preview/CatalogPinRecovery.kt", 13, "Read-only exact-pin inspection"),
    ("preview/src/main/kotlin/ai/pickyour/android/preview/CatalogPinRecovery.kt", 132, "catalog_pin_version_missing"),
    ("core/src/main/kotlin/ai/pickyour/core/evaluation/ReferenceSelectionContext.kt", 8, "credential references"),
    ("preview/src/main/AndroidManifest.xml", 2, 'allowBackup="false"'),
    ("preview/src/main/AndroidManifest.xml", 4, 'usesCleartextTraffic="false"'),
]

# Files the runbook may cite (approved set). A citation to any other file fails.
APPROVED_FILES = {
    "preview/build.gradle.kts",
    "core/src/main/kotlin/ai/pickyour/core/configuration/ClientEnvironmentAdmission.kt",
    "core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt",
    "core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt",
    "preview/src/main/kotlin/ai/pickyour/android/preview/CatalogPinRecovery.kt",
    "core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt",
    "preview/src/main/AndroidManifest.xml",
    "core/src/main/kotlin/ai/pickyour/core/evaluation/ReferenceSelectionContext.kt",
    "docs/security-response/exercises/2026-10-19.json",
    "scripts/exercise_security_response.py",
    "scripts/check_secrets.py",
    "docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md",
    "docs/decisions/0009-android-33-acceptance-record.md",
    "docs/delivery/android/work-packages/17.04.md",
}

# Short names the runbook uses in prose, mapped to their full repo path so a
# shorthand citation still resolves and is checked against the approved set.
SHORT_NAME_MAP = {
    "CatalogPinRecovery.kt": "preview/src/main/kotlin/ai/pickyour/android/preview/CatalogPinRecovery.kt",
    "FrozenDeploymentManifest.kt": "core/src/main/kotlin/ai/pickyour/core/contracts/FrozenDeploymentManifest.kt",
    "LocalDraftStore.kt": "core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt",
    "PreviewCatalogPinResolver.kt": "core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt",
}

# Required section headings in the runbook.
REQUIRED_SECTIONS = [
    "# Android incident and restore runbooks",
    "## 1. Bad app release",
    "## 2. Superseded pinned catalog",
    "## 3. Compromised data",
    "## 4. Existing drill pattern",
    "## 5. Owner questions",
    "## 6. What these runbooks do NOT do",
]


class RunbookCheckFailure(RuntimeError):
    pass


def _read_line(root: Path, rel: str, lineno: int) -> str:
    path = root / rel
    if not path.is_file():
        raise RunbookCheckFailure(f"cited file is absent: {rel}")
    lines = path.read_text(encoding="utf-8").splitlines()
    if lineno < 1 or lineno > len(lines):
        raise RunbookCheckFailure(f"cited line {lineno} is out of range for {rel} ({len(lines)} lines)")
    return lines[lineno - 1]


# What can open, close or be skipped in each lexical context of a Gradle Kotlin file.
_KOTLIN_TOKENS = {
    "{": re.compile(r"""//[^\n]*|/\*|"{3}|"|'(?:\\.|[^'\\\n])*'|[{}]"""),
    "/*": re.compile(r"/\*|\*/"),
    '"': re.compile(r'\\.|\$\{|"|\n'),
    '"""': re.compile(r'\$\{|"{3,}'),
}


def _is_gradle_code_line(path: Path, lineno: int) -> bool:
    """Check whether the cited line starts outside a Gradle comment or string."""
    prefix = "\n".join(path.read_text(encoding="utf-8").splitlines()[:lineno - 1])
    stack = ["{"]
    offset = 0
    while token := _KOTLIN_TOKENS[stack[-1]].search(prefix, offset):
        offset = token.end()
        context, marker = stack[-1], token.group()
        if context == "{":
            if marker in _KOTLIN_TOKENS:
                stack.append(marker)
            elif marker == "}" and len(stack) > 1:
                stack.pop()
        elif marker == "${":
            stack.append("{")  # a template expression is code until its closing brace
        elif marker == "/*":
            stack.append(marker)  # Kotlin block comments nest
        elif not marker.startswith("\\"):
            stack.pop()
    return set(stack) == {"{"}


def check_label_value(root: Path, rows=None) -> int:
    """Each label-with-value row: the cited line must bind label to value.

    rows defaults to the module table; the test passes mutant rows for B5.
    """
    if rows is None:
        rows = LABEL_VALUE_ROWS
    n = 0
    for rel, lineno, label, value in rows:
        line = _read_line(root, rel, lineno)
        # label\s*=\s*value with a boundary so the value is not a prefix of a longer one
        pattern = r"\b" + re.escape(label) + r"\s*=\s*" + re.escape(value) + r"(?![0-9_])"
        sdk_literal = label in ("minSdk", "targetSdk")
        if sdk_literal:
            # These are literal Gradle assignments. A comment or expression is not evidence.
            pattern = rf"^\s*{label}\s*=\s*{value}\s*(?://.*)?$"
        if not re.search(pattern, line):
            raise RunbookCheckFailure(
                f"label-with-value not bound at {rel}:{lineno}: expected {label}={value}, line is {line.strip()!r}")
        if sdk_literal and not _is_gradle_code_line(root / rel, lineno):
            raise RunbookCheckFailure(f"{label} is inside a comment or raw string at {rel}:{lineno}")
        n += 1
    return n


def check_qualitative(root: Path, rows=None) -> int:
    """Each qualitative row: the cited line must contain the substring.

    rows defaults to the module table; the test passes mutant rows for B6.
    """
    if rows is None:
        rows = QUALITATIVE_ROWS
    n = 0
    for rel, lineno, substring in rows:
        line = _read_line(root, rel, lineno)
        if substring not in line:
            raise RunbookCheckFailure(
                f"substring not found at {rel}:{lineno}: expected {substring!r}, line is {line.strip()!r}")
        n += 1
    return n


def check_runbook_citations(root: Path, text: str) -> int:
    """Resolve both ends of each span. Backtick shorthand stays within its list item."""
    # Pair backticks over the whole block: a code span may wrap onto the next line.
    code_or_bare = re.compile(
        r"(?<!`)(?P<ticks>`+)(?!`)(?P<code>.+?)(?<!`)(?P=ticks)(?!`)"
        r"|(?P<path>[A-Za-z0-9_./-]+):(?P<span>\d[^\s`|]*)", re.DOTALL)
    quoted = re.compile(r"([A-Za-z0-9_./-]*):(\d.*)", re.DOTALL)
    bare = re.compile(r"([A-Za-z0-9_./-]+):(\d[^\s|]*)")
    blocks = [[]]
    for line in text.splitlines():
        if not line.strip() or re.match(r"^\s*(?:[-+*]|\d+[.)])(?:\s|$)", line):
            blocks.append([])
        blocks[-1].append(line)
    cited = set()
    for block in blocks:
        resolved = None
        citations = []
        for match in code_or_bare.finditer("\n".join(block)):
            code = match["code"]
            if code is None:
                citations.append((match["path"], match["span"].rstrip(".,;:!?)]}\"'*_")))
            elif whole := quoted.fullmatch(code.strip()):
                citations.append(whole.groups())
            else:
                citations.extend(bare.findall(code))
        for rel, span in citations:
            if rel:
                resolved = SHORT_NAME_MAP.get(rel, rel)
                if not resolved.startswith(("core/", "preview/", "docs/", "scripts/", "contracts/")):
                    resolved = None
                    continue
                if resolved not in APPROVED_FILES:
                    raise RunbookCheckFailure(f"runbook cites a file outside the approved set: {rel}")
            if resolved is None:
                raise RunbookCheckFailure(f"relative citation has no source: :{span}")
            if not re.fullmatch(r"\d+(?:-\d+)?", span):
                raise RunbookCheckFailure(f"invalid line range: {resolved}:{span}")
            first, _, last = span.partition("-")
            start, end = int(first), int(last or first)
            if end < start:
                raise RunbookCheckFailure(f"reversed line range: {resolved}:{span}")
            _read_line(root, resolved, start)
            if end != start:
                _read_line(root, resolved, end)
            cited.add((resolved, start, end))
    n = len(cited)
    if n < MIN_CITATIONS:
        raise RunbookCheckFailure(
            f"runbook cites {n} approved file:line references; expected at least {MIN_CITATIONS}")
    return n


def check_doc_values(root: Path, text: str, rows=None) -> int:
    """Every value the runbook states for a pinned label must match its source line.

    The pin table alone proves the source still says what the table says; it cannot
    see a runbook that states a different number in prose. Each place the runbook
    binds a table label to a number (``versionCode 1``, ``MAX_BYTES = 1_048_576``,
    ``applicationVersionCode to 1``) is compared with the table's value, so the two
    cannot drift apart silently.

    The minimum and target SDK claims must also cite their specific Gradle lines.
    rows defaults to the module table; the test passes a mutant row for B7.
    """
    if rows is None:
        rows = LABEL_VALUE_ROWS
    # Citations are stripped first so a line number (":20") cannot be read as a value.
    prose = re.sub(r"[A-Za-z0-9_./-]+:\d+(?:-\d+)?", " ", text)
    n = 0
    for rel, lineno, label, value in rows:
        if label in ("minSdk", "targetSdk"):
            evidence = rf"\b{label}\s+{value}\s+\(`{re.escape(rel)}:{lineno}`\)"
            if not re.search(evidence, text):
                raise RunbookCheckFailure(f"missing {label} {value} evidence at {rel}:{lineno}")
        pattern = (r"(?<![A-Za-z0-9_])" + re.escape(label)
                   + r"\s*(?:=|:|\bis\b|\bto\b)?\s*([0-9][0-9_]*)")
        for match in re.finditer(pattern, prose):
            stated = match.group(1)
            if stated != value:
                raise RunbookCheckFailure(
                    f"runbook states {label} {stated} but {rel}:{lineno} states {label} {value}")
        n += 1
    return n


def check_sections(text: str) -> int:
    n = 0
    for section in REQUIRED_SECTIONS:
        if section not in text:
            raise RunbookCheckFailure(f"required section missing: {section!r}")
        n += 1
    return n


def check_counts_recomputed(root: Path, text: str) -> int:
    """Recompute the runbook's claimed counts from the source lines."""
    n = 0
    # The runbook claims "MAX_HISTORY = 128" and "MAX_BYTES = 1_048_576".
    # Recompute from LocalDraftStore.kt:291/:292 and confirm the runbook states them.
    for rel, lineno, label, value in [
        ("core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt", 291, "MAX_BYTES", "1_048_576"),
        ("core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt", 292, "MAX_HISTORY", "128"),
    ]:
        line = _read_line(root, rel, lineno)
        m = re.search(re.escape(label) + r"\s*=\s*([0-9_]+)", line)
        if not m:
            raise RunbookCheckFailure(f"cannot recompute {label} at {rel}:{lineno}")
        actual = m.group(1)
        if actual != value:
            raise RunbookCheckFailure(f"recomputed {label}={actual} at {rel}:{lineno}, runbook claims {value}")
        # The runbook must state the claim too.
        if not re.search(re.escape(label) + r"\s*=\s*" + re.escape(value), text):
            raise RunbookCheckFailure(f"runbook does not state {label} = {value}")
        n += 1
    return n


def main() -> int:
    if not RUNBOOK.is_file():
        print(f"FAIL: runbook absent at {RUNBOOK}")
        return 1
    text = RUNBOOK.read_text(encoding="utf-8")
    total = 0
    try:
        total += check_label_value(ROOT)
        total += check_qualitative(ROOT)
        total += check_runbook_citations(ROOT, text)
        total += check_doc_values(ROOT, text)
        total += check_sections(text)
        total += check_counts_recomputed(ROOT, text)
    except RunbookCheckFailure as error:
        print(f"FAIL: {error}")
        return 1
    print(f"rows checked: {total}")
    print("PASS: every citation, label and stated value resolves at the line it names in this tree;"
          " the baseline sha the runbook records is not verified by this checker")
    return 0


if __name__ == "__main__":
    sys.exit(main())