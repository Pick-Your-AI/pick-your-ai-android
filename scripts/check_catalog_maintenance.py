#!/usr/bin/env python3
"""Pin the Android catalog-maintenance runbook's citations to the lines they name in this tree.

Stdlib only, Python 3.12+. The checker verifies that every file:line citation the runbook
makes resolves in this tree, that every claimed count is recomputed from the cited source
line with its label (label-with-value, so a bare number satisfied by another number on the
same line cannot pass), that every value the runbook states in prose for a pinned label
matches that label's cited source line, that the runbook cites only approved files, that the
required sections are present, that the retraction and audit sections state their measured
absence with the search named, and that each owner question carries at least two options and
one approved file:line. It prints "rows checked: N" and PASS/FAIL, exiting 0 on pass and 1 on
any failure.

It reads the tree it runs in and nothing else: it does not consult git, so it cannot tell
whether the tree is the baseline commit the runbook records, and it does not claim to. Nor is
it wired into CI; run it by hand (or its suite in scripts/tests).
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RUNBOOK = ROOT / "docs" / "CATALOG_MAINTENANCE_RUNBOOK.md"

# The baseline commit every citation is measured at.
BASELINE = "3d04c93056d2a7db6e5ea119f97dc8f26fee01d6"

# The runbook carries exactly 25 distinct approved named file:line pairs (measured at 3d04c930,
# enumerated by the checker's own citation scan: distinct pairs, no skips, nothing outside the
# approved set). The floor is that exact count, so losing even one citation drops below it
# and fails; a runbook that lost all its citations would otherwise pass silently because
# nothing resolves and nothing fails.
MIN_CITATIONS = 25

# label-with-value rows: (file, line, label, value). The cited source line must contain the
# label bound to the value (label\s*=\s*value with a digit/underscore boundary), so a wrong
# value or a bare-number collision is caught.
LABEL_VALUE_ROWS = [
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 88, "MAX_BYTES", "1_048_576"),
    ("core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt", 287, "CURRENT_CLEANUP_ENTRIES", "256"),
]

# qualitative rows: (file, line, required_substring). The cited source line must contain the substring.
QUALITATIVE_ROWS = [
    ("core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt", 17, "VERSION_PINNED, CURRENT_STATE"),
    ("core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt", 46, "sealed interface EvidenceFreshness"),
    ("core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt", 50, "DateUnavailable"),
    ("core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt", 84, "when (claim.factClass)"),
    ("core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt", 86, "FactClass.CURRENT_STATE"),
    ("core/src/main/kotlin/ai/pickyour/core/pricing/CostEstimateAdapter.kt", 62, "CostEvidence.NOT_ESTABLISHED"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 27, "never its active pointer or a latest-version match"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 80, "EXACT_VERSION_MISSING"),
    ("core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt", 62, "pinned hashes remain readable after activation of newer bytes"),
    ("core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt", 103, "Ordinary install/pinned never reclaim old pins"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt", 95, "explicitly stale while it is not the current result"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt", 96, "val stale: PreviewAnalysisReport"),
    ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt", 106, "superseding/closing discards their callbacks"),
    ("docs/SOURCE_USE_REGISTER.md", 3, "versioned register"),
    ("docs/SOURCE_USE_REGISTER.md", 6, "Not approved for integration"),
    ("docs/SOURCE_USE_REGISTER.md", 9, "Checking the register itself never approves a source"),
    ("modules.toml", 39, "frozen = true"),
    ("docs/API_CONSUMER_INTAKE.md", 96, "retraction/freshness"),
    ("docs/EVIDENCE_POLICY.md", 50, "retractions, supersession and notifications"),
    ("docs/ANDROID_PREVIEW.md", 233, "retractions, supersession and change notification"),
    ("docs/CONTRACT_ADOPTION.md", 3, "43-file"),
    ("docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md", 43, "Operational metadata: audit"),
    ("docs/SECURITY_RESPONSE.md", 64, "audit records"),
]

# Files the runbook may cite (approved set). A citation to any other file fails.
APPROVED_FILES = {
    "core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt",
    "core/src/main/kotlin/ai/pickyour/core/pricing/CostEstimateAdapter.kt",
    "core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt",
    "core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt",
    "core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt",
    "docs/SOURCE_USE_REGISTER.md",
    "docs/ANDROID_PREVIEW.md",
    "docs/EVIDENCE_POLICY.md",
    "docs/API_CONSUMER_INTAKE.md",
    "docs/CONTRACT_ADOPTION.md",
    "docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md",
    "docs/SECURITY_RESPONSE.md",
    "modules.toml",
}

# Short names the runbook uses in prose, mapped to their full repo path so a shorthand citation
# still resolves and is checked against the approved set. modules.toml is a root-level file, so
# it maps to itself.
SHORT_NAME_MAP = {
    "EvidencePresentationPolicy.kt": "core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt",
    "CostEstimateAdapter.kt": "core/src/main/kotlin/ai/pickyour/core/pricing/CostEstimateAdapter.kt",
    "PreviewCatalogPinResolver.kt": "core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt",
    "VerifiedArtifactCache.kt": "core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt",
    "PreviewDraftAnalysis.kt": "core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftAnalysis.kt",
    "modules.toml": "modules.toml",
}

# Required section headings in the runbook.
REQUIRED_SECTIONS = [
    "# Android catalog maintenance runbook",
    "## 1. Maintenance register and permitted rechecks",
    "## 2. Freshness",
    "## 3. Supersession",
    "## 4. Retraction",
    "## 5. Stale prices and stale reports",
    "## 6. Audit",
    "## 7. Owner questions",
    "## 8. What this runbook does NOT do",
]

# Sections that must state a measured absence with the search named.
ABSENCE_SECTIONS = ["## 4. Retraction", "## 6. Audit"]

# Owner questions the runbook must carry, each with at least two options and one approved file:line.
OWNER_QUESTIONS = ["Q1", "Q2", "Q3", "Q4"]

CITATION_PATTERN = re.compile(r"([A-Za-z0-9_./-]+):(\d+)")

# Every line reference in the runbook, including the end of a range (file.kt:84-88) and a bare
# reference that continues the file named just before it (file.kt:62 and :103).
REFERENCE_PATTERN = re.compile(r"(?<![A-Za-z0-9_./-])([A-Za-z0-9_./-]*):(\d+)(?:-(\d+))?")

# A reference whose name ends in one of these is a file citation and must resolve to the
# approved set; anything else (a bare word before a colon) is not a citation.
FILE_SUFFIXES = (".kt", ".kts", ".java", ".md", ".toml", ".py", ".json", ".yml", ".yaml", ".xml", ".gradle")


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


def _section(text: str, heading: str) -> str:
    """Return the body of a '## ' section, up to the next '## ' heading."""
    lines = text.splitlines()
    start = None
    for i, line in enumerate(lines):
        if line.strip() == heading:
            start = i + 1
            break
    if start is None:
        raise RunbookCheckFailure(f"required section missing: {heading!r}")
    end = len(lines)
    for j in range(start, len(lines)):
        if lines[j].startswith("## "):
            end = j
            break
    return "\n".join(lines[start:end])


def check_label_value(root: Path, rows=None) -> int:
    """Each label-with-value row: the cited line must bind label to value.

    rows defaults to the module table; the test passes mutant rows for B5.
    """
    if rows is None:
        rows = LABEL_VALUE_ROWS
    n = 0
    for rel, lineno, label, value in rows:
        line = _read_line(root, rel, lineno)
        pattern = re.escape(label) + r"\s*=\s*" + re.escape(value) + r"(?![0-9_])"
        if not re.search(pattern, line):
            raise RunbookCheckFailure(
                f"label-with-value not bound at {rel}:{lineno}: expected {label}={value}, line is {line.strip()!r}")
        n += 1
    return n


def check_qualitative(root: Path, rows=None) -> int:
    """Each qualitative row: the cited line must contain the substring.

    rows defaults to the module table; the test passes a mutant row for B6.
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


def check_runbook_citations(root: Path, text: str, pinned=None) -> int:
    """Every file:line the runbook cites must resolve and be in the approved set.

    Both ends of a range are resolved, and a bare ':N' is resolved against the file named just
    before it. The floor counts distinct named (file, start line) pairs. Every cited (file, start
    line) must also be a pinned row (QUALITATIVE_ROWS or LABEL_VALUE_ROWS, whose source line is
    checked), and every pinned row must be cited, so a citation moved to another line fails.
    """
    cited = set()
    pairs = set()  # every resolved (file, start line), bare ':N' included
    last = None
    for match in REFERENCE_PATTERN.finditer(text):
        rel, start, end = match.group(1), int(match.group(2)), match.group(3)
        if rel == "":
            if last is None:
                raise RunbookCheckFailure(f"bare line reference :{start} names no file before it")
            resolved = last
        elif rel in SHORT_NAME_MAP:
            resolved = SHORT_NAME_MAP[rel]
        elif rel.startswith(("core/", "preview/", "docs/", "scripts/", "contracts/")) or rel.endswith(FILE_SUFFIXES) \
                or "/" in rel or "." in rel or (root / rel).is_file():
            resolved = rel
        else:
            continue  # a word before a colon, not a file citation
        if resolved not in APPROVED_FILES:
            raise RunbookCheckFailure(f"runbook cites a file outside the approved set: {rel}")
        _read_line(root, resolved, start)  # raises if absent/out of range
        if end is not None:
            if int(end) < start:
                raise RunbookCheckFailure(f"runbook cites a reversed range: {match.group(0)}")
            _read_line(root, resolved, int(end))
        pairs.add((resolved, start))
        if rel:
            cited.add((rel, start))
            last = resolved
    n = len(cited)
    if n < MIN_CITATIONS:
        raise RunbookCheckFailure(
            f"runbook cites {n} approved file:line references; expected at least {MIN_CITATIONS}")
    if pinned is None:
        pinned = [(rel, lineno) for rel, lineno, *_ in QUALITATIVE_ROWS + LABEL_VALUE_ROWS]
    pinned = set(pinned)
    for rel, lineno in sorted(pairs - pinned):
        raise RunbookCheckFailure(f"runbook cites {rel}:{lineno}, which is not a pinned row")
    for rel, lineno in sorted(pinned - pairs):
        raise RunbookCheckFailure(f"pinned row {rel}:{lineno} is never cited by the runbook")
    return n


def check_doc_values(root: Path, text: str, rows=None) -> int:
    """Every value the runbook states for a pinned label must match its source line.

    The pin table alone proves the source still says what the table says; it cannot see a
    runbook that states a different number in prose. Each place the runbook binds a table label
    to a number is compared with the table's value, so the two cannot drift apart silently.

    A label the runbook never states carries nothing to contradict and is skipped.
    rows defaults to the module table; the test passes a mutant row for B7.
    """
    if rows is None:
        rows = LABEL_VALUE_ROWS
    prose = re.sub(r"[A-Za-z0-9_./-]+:\d+(?:-\d+)?", " ", text)
    n = 0
    for rel, lineno, label, value in rows:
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
    for rel, lineno, label, value in [
        ("core/src/main/kotlin/ai/pickyour/core/preview/PreviewCatalogPinResolver.kt", 88, "MAX_BYTES", "1_048_576"),
        ("core/src/main/kotlin/ai/pickyour/core/cache/VerifiedArtifactCache.kt", 287, "CURRENT_CLEANUP_ENTRIES", "256"),
    ]:
        line = _read_line(root, rel, lineno)
        m = re.search(re.escape(label) + r"\s*=\s*([0-9_]+)", line)
        if not m:
            raise RunbookCheckFailure(f"cannot recompute {label} at {rel}:{lineno}")
        actual = m.group(1)
        if actual != value:
            raise RunbookCheckFailure(f"recomputed {label}={actual} at {rel}:{lineno}, runbook claims {value}")
        if not re.search(re.escape(label) + r"\s*=\s*" + re.escape(value), text):
            raise RunbookCheckFailure(f"runbook does not state {label} = {value}")
        n += 1
    return n


def check_absence_statements(text: str) -> int:
    """The retraction and audit sections must state measured absence with the search named."""
    n = 0
    for heading in ABSENCE_SECTIONS:
        body = _section(text, heading)
        if "measured absent" not in body:
            raise RunbookCheckFailure(f"section {heading!r} does not state 'measured absent'")
        if "grep -rniE" not in body:
            raise RunbookCheckFailure(f"section {heading!r} does not name its search (grep -rniE)")
        n += 1
    return n


def check_owner_questions(text: str) -> int:
    """Each owner question lists at least two options and one approved file:line."""
    section = _section(text, "## 7. Owner questions")
    n = 0
    for q in OWNER_QUESTIONS:
        start = section.find(f"{q}.")
        if start < 0:
            raise RunbookCheckFailure(f"owner question {q} is missing from the runbook")
        end = len(section)
        for marker in [f"Q{int(q[1:]) + 1}.", "Record home:"]:
            pos = section.find(marker, start + 1)
            if pos >= 0:
                end = min(end, pos)
        block = section[start:end]
        if "(a)" not in block or "(b)" not in block:
            raise RunbookCheckFailure(f"owner question {q} does not list at least two options")
        found = False
        for match in CITATION_PATTERN.finditer(block):
            rel = match.group(1)
            resolved = SHORT_NAME_MAP.get(rel, rel)
            if resolved in APPROVED_FILES:
                found = True
                break
        if not found:
            raise RunbookCheckFailure(f"owner question {q} carries no approved file:line")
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
        total += check_absence_statements(text)
        total += check_owner_questions(text)
    except RunbookCheckFailure as error:
        print(f"FAIL: {error}")
        return 1
    print(f"rows checked: {total}")
    print("PASS: every citation, label, stated value, section, absence statement and owner question"
          " resolves at the line it names in this tree; the baseline sha the runbook records is not"
          " verified by this checker, and it is not wired into CI")
    return 0


if __name__ == "__main__":
    sys.exit(main())
