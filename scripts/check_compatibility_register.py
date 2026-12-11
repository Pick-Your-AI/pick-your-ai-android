#!/usr/bin/env python3
"""check_compatibility_register.py - verify docs/COMPATIBILITY_REGISTER.md against the tree.

Stdlib only. Compatible with Python 3.12 (no 3.13+ features).

Six assertions:
  A1  every cited file:line still holds EVERY claimed token (case-insensitive,
      because the register is a human-readable summary of the source line). A
      claimed token is a version, hash, number, code identifier, or enum constant;
      date components and lowercase prose are not claims. Rows that cite no line
      have their value COMPUTED from the whole file (line count, entry count,
      pin count).
  A2  every row has an owner ROLE drawn from the allowed-role allowlist.
  A3  no row points into a changed contracts/v1 or FROZEN_* path: a cited frozen
      contract file's on-disk SHA-256 equals the import manifest's recorded SHA-256,
      and the manifest anchor is consistent with contracts/v1/UPSTREAM_SHA256SUMS.
  A4  no row cites an absent file.
  A5  every date stated in a prose policy fact is held by that fact's cited source
      lines. Dates were stripped from A1's claim tokens, which left the one claim that
      can cost a release unchecked; "official sources accessed <date>" is retrieval
      metadata and is not checked.
  A6  the row set is pinned to EXPECTED_ITEMS: a missing row, an added row or a
      duplicate is a finding. Without the pin, deleting an obligation still printed a
      smaller count and exited 0.

Exit 0 when all rows pass, 1 when any assertion fails. Each failure is reported as
  ASSERTION <id> <row-item>: <message>
"""
import hashlib
import json
import os
import re
import sys

ALLOWED_ROLES = {
    "repository maintainer",
    "release qualification owner",
    "contract lane owner",
    "support/operations owner",
}

CITATION_RE = re.compile(
    r"([A-Za-z0-9_./-]+\.[A-Za-z][A-Za-z0-9]*)"
    r"(?::(\d+)(?:-(\d+))?)?"
)
VERSION_RE = re.compile(r"\d+\.\d+(?:\.\d+)*")
HASH_RE = re.compile(r"\b[0-9a-f]{32,}\b")
IDENT_RE = re.compile(r"\b[A-Za-z][A-Za-z0-9_]{6,}\b")
INT_RE = re.compile(r"\b\d{2,}\b")
DATE_RE = re.compile(r"\d{4}-\d{2}(?:-\d{2})?")
# uppercase enum-style constants such as JVM_17 (short, so IDENT_RE misses them)
ENUM_RE = re.compile(r"\b[A-Z]{2,}_[A-Z0-9]+\b")

# The register's row set is PINNED. A register whose purpose is "no obligation is
# forgotten" must fail when a row disappears, not report a smaller count and pass.
EXPECTED_ITEMS = (
    "Gradle distribution",
    "Wrapper jar SHA-256",
    "Strict dependency verification",
    "Kotlin",
    "JVM toolchain",
    "Kotlin jvmTarget",
    "Java release",
    "Android Gradle Plugin",
    "Preview module inclusion",
    "Dependency locking",
    "Gradle lockfile",
    "Python reference pins",
    "compileSdk and targetSdk",
    "minSdk",
    "Frozen shared contracts",
    "Platform policy obligations",
)

# A "Source: path:line" line closes a prose fact; the dates in that fact are claims too.
SOURCE_LINE_RE = re.compile(r"Source:\s*([A-Za-z0-9_./-]+\.[A-Za-z][A-Za-z0-9]*):(\d+)(?:-(\d+))?")
FULL_DATE_RE = re.compile(r"\b(\d{4}-\d{2}-\d{2})\b")

MANIFEST_REL = "contracts/v1/IMPORT_MANIFEST.json"
UPSTREAM_REL = "contracts/v1/UPSTREAM_SHA256SUMS"


def parse_rows(text):
    rows = []
    for line in text.splitlines():
        if not line.startswith("| "):
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) < 6:
            continue
        if cells[0] == "Item" or set(cells[0]) <= set("- "):
            continue
        rows.append({
            "item": cells[0], "value": cells[1], "source": cells[2],
            "owner": cells[3], "trigger": cells[4], "status": cells[5],
        })
    return rows


def parse_citations(source):
    out = []
    for m in CITATION_RE.finditer(source):
        out.append((m.group(1),
                    int(m.group(2)) if m.group(2) else None,
                    int(m.group(3)) if m.group(3) else None))
    return out


def read_lines(tree, path):
    fp = os.path.join(tree, path)
    if not os.path.isfile(fp):
        return None
    with open(fp, encoding="utf-8", errors="replace") as fh:
        return fh.read().splitlines()


def claim_tokens(value):
    """Tokens the register CLAIMS the source supports.

    A claimed token is a version, hash, number, or code identifier. Date
    components (YYYY-MM-DD) are access metadata and all-lowercase words are
    prose descriptions -- neither is a source claim, so neither is required.
    """
    cleaned = value.replace("-P", "")
    versions = VERSION_RE.findall(cleaned)
    hashes = HASH_RE.findall(cleaned)
    if versions or hashes:
        # a specific version or hash IS the claim; never fall back to sub-tokens
        return versions + hashes
    nodate = DATE_RE.sub(" ", cleaned)
    toks = [t for t in IDENT_RE.findall(nodate)
            if t not in ("contract_version",) and not t.islower()]
    toks += [t for t in INT_RE.findall(nodate) if len(t) >= 2]
    for t in ENUM_RE.findall(nodate):
        if t not in toks:
            toks.append(t)
    return toks


def _token_held(tok, blob):
    """Is a claimed token held by the cited source blob?

    A bare number must appear as a STANDALONE number, not glued inside a larger
    token: "17" must not be satisfied by the enum constant JVM_17. A left period
    is excluded so "26" in a version like 8.26 is not matched, but a trailing or
    leading period is allowed (sentence punctuation). Non-numeric tokens match
    case-insensitively as substrings, because the register summarises the source
    (e.g. "toolchain" vs "jvmToolchain").
    """
    if tok.isdigit():
        return re.search(r"(?<![0-9A-Za-z_.])" + re.escape(tok) + r"(?![0-9A-Za-z_])",
                         blob) is not None
    return tok.lower() in blob


def compute_value(path, lines):
    """Compute the checkable counts for rows that cite no line."""
    out = {}
    base = os.path.basename(path)
    if base == "verification-metadata.xml":
        out["lines"] = len(lines)
    elif base == "gradle.lockfile":
        deps = [l for l in lines if l.strip() and not l.startswith("#")
                and not l.strip().startswith("empty=")]
        out["entries"] = len(deps)
        out["lines"] = len(lines)
    elif base == "requirements-contracts.txt":
        pins = [l for l in lines if l.strip() and not l.startswith("#")]
        out["pins"] = len(pins)
    elif base == "requirements-contracts.lock":
        out["hashes"] = sum(1 for l in lines if "--hash=sha256:" in l)
        out["require_hashes"] = any("--require-hashes" in l for l in lines)
    elif base == "IMPORT_MANIFEST.json":
        try:
            data = json.loads("\n".join(lines))
        except ValueError:
            return out
        files = data.get("files")
        if isinstance(files, list):
            out["files"] = len(files)
    return out


def extract_counts(value):
    """Pull the claimed counts out of a value cell."""
    out = {}
    m = re.search(r"(\d+)\s+locked dependency entr", value)
    if m:
        out["entries"] = int(m.group(1))
    m = re.search(r"\((\d+)\s+lines\)", value)
    if m:
        out["lines"] = int(m.group(1))
    m = re.search(r"(\d[\d,]*)\s+lines", value)
    if m:
        out["lines"] = int(m.group(1).replace(",", ""))
    m = re.search(r"(\d+)\s+packages", value)
    if m:
        out["pins"] = int(m.group(1))
    m = re.search(r"(\d+)\s+files in the import manifest", value)
    if m:
        out["files"] = int(m.group(1))
    return out


def check_a1(row, tree, findings):
    item = row["item"]
    value = row["value"]
    cites = parse_citations(row["source"])
    if not cites:
        findings.append(("A1", item, "no source citation parsed"))
        return
    line_blobs = []
    for path, lo, hi in cites:
        lines = read_lines(tree, path)
        if lines is None:
            continue  # A4 owns absent files
        if lo is None:
            computed = compute_value(path, lines)
            claimed = extract_counts(value)
            if computed and claimed:
                for label, want in claimed.items():
                    got = computed.get(label)
                    if got is not None and got != want:
                        findings.append(("A1", item,
                            "%s: claimed %s %s but file computes %s" % (path, want, label, got)))
            continue
        if lo > len(lines):
            findings.append(("A1", item, "%s:%s out of range" % (path, lo)))
            continue
        hi = hi if hi else lo
        hi = min(hi, len(lines))
        line_blobs.append(" ".join(lines[lo - 1:hi]))
        # a line citation of the import manifest still needs its file count computed
        # from the whole file; the line blob alone cannot prove the count.
        if os.path.basename(path) == "IMPORT_MANIFEST.json":
            computed = compute_value(path, lines)
            claimed = extract_counts(value)
            if computed.get("files") is not None and claimed.get("files") is not None \
                    and computed["files"] != claimed["files"]:
                findings.append(("A1", item,
                    "%s: claimed %s files in the import manifest but it computes %s"
                    % (path, claimed["files"], computed["files"])))
    tokens = claim_tokens(value)
    if tokens and line_blobs:
        # every claimed token must be held by the cited lines. A bare number must
        # appear standalone (so "17" is not satisfied by the enum constant JVM_17);
        # other tokens match case-insensitively because the register summarises the
        # source (e.g. "toolchain" vs "jvmToolchain").
        blob = " ".join(line_blobs).lower()
        missing = [tok for tok in tokens if not _token_held(tok, blob)]
        if missing:
            findings.append(("A1", item,
                "cited lines do not hold claimed value (missing %s)" % missing))


def check_a2(row, findings):
    item = row["item"]
    owner = row["owner"]
    if not owner:
        findings.append(("A2", item, "empty owner role"))
        return
    if owner not in ALLOWED_ROLES:
        findings.append(("A2", item, "owner is not an allowed role: %s" % owner))


def _load_upstream(tree):
    out = {}
    fp = os.path.join(tree, UPSTREAM_REL)
    if not os.path.isfile(fp):
        return out
    with open(fp, encoding="utf-8", errors="replace") as fh:
        for line in fh:
            line = line.strip()
            if not line:
                continue
            parts = line.split(None, 1)
            if len(parts) == 2:
                out[parts[1].strip()] = parts[0].strip()
    return out


def check_a3(row, tree, findings):
    item = row["item"]
    manifest_fp = os.path.join(tree, MANIFEST_REL)
    if not os.path.isfile(manifest_fp):
        return  # A4 owns an absent manifest
    with open(manifest_fp, encoding="utf-8") as fh:
        data = json.load(fh)
    entries = data.get("files", [])
    listed = {f.get("path"): f for f in entries}
    upstream = _load_upstream(tree)
    cited_frozen = False
    for path, lo, hi in parse_citations(row["source"]):
        if not (path.startswith("contracts/v1/") or "FROZEN_" in path):
            continue
        cited_frozen = True
        base = os.path.basename(path)
        if base == "IMPORT_MANIFEST.json" or base == "UPSTREAM_SHA256SUMS":
            continue  # the anchors are verified below, not as frozen files
        rel = path[len("contracts/v1/"):] if path.startswith("contracts/v1/") else path
        entry = listed.get(rel)
        if entry is None:
            findings.append(("A3", item,
                "cites frozen path not in the import manifest: %s" % path))
            continue
        fp = os.path.join(tree, "contracts", "v1", rel)
        if not os.path.isfile(fp):
            continue  # A4 owns an absent frozen file
        with open(fp, "rb") as fh:
            actual = hashlib.sha256(fh.read()).hexdigest()
        if actual != entry.get("sha256"):
            findings.append(("A3", item,
                "frozen file changed: %s (on-disk sha256 != manifest sha256)" % path))
    if not cited_frozen:
        return
    # the manifest anchor must stay consistent with UPSTREAM_SHA256SUMS
    for f in entries:
        sp = f.get("source_path")
        want = f.get("sha256")
        got = upstream.get(sp)
        if got is None:
            findings.append(("A3", item,
                "manifest entry has no UPSTREAM_SHA256SUMS record: %s" % sp))
        elif got != want:
            findings.append(("A3", item,
                "frozen contract record mismatch: %s (UPSTREAM sha256 != manifest sha256)" % sp))


def check_a4(row, tree, findings):
    item = row["item"]
    for path, lo, hi in parse_citations(row["source"]):
        if not os.path.isfile(os.path.join(tree, path)):
            findings.append(("A4", item, "absent file: %s" % path))


def check_a5(text, tree, findings):
    """A date stated in a prose fact must be held by that fact's cited source lines.

    A policy date is the one claim in the register that can cost a release, and it
    sits in prose rather than a table cell, so A1 never saw it.
    """
    buffer_lines = []
    for line in text.splitlines():
        if not line.strip():
            buffer_lines = []          # a fact is one paragraph, never the whole file
            continue
        m = SOURCE_LINE_RE.search(line)
        if not m:
            buffer_lines.append(line)
            continue
        path, lo, hi = m.group(1), int(m.group(2)), int(m.group(3) or m.group(2))
        fact = "\n".join(buffer_lines + [line])
        buffer_lines = []
        # "official sources accessed <date>" is retrieval metadata, not a policy claim
        fact = re.sub(r"accessed\s+\d{4}-\d{2}-\d{2}", "accessed DATE", fact)
        dates = FULL_DATE_RE.findall(fact)
        if not dates:
            continue
        lines = read_lines(tree, path)
        if lines is None:
            continue  # A4 owns an absent file
        blob = "\n".join(lines[lo - 1:hi])
        for d in dates:
            if d not in blob:
                findings.append(("A5", path + ":%d" % lo,
                                 "date %s is not held by the cited lines" % d))


def check_a6(rows, findings):
    """The row set is pinned: a missing or added row is a finding, not a new count."""
    present = [r["item"] for r in rows]
    for want in EXPECTED_ITEMS:
        if want not in present:
            findings.append(("A6", want, "row is missing from the register"))
    for got in present:
        if got not in EXPECTED_ITEMS:
            findings.append(("A6", got, "row is not in the pinned row set"))
    if len(present) != len(set(present)):
        findings.append(("A6", "row set", "a row item appears more than once"))


def check(register_path, tree):
    with open(register_path, encoding="utf-8") as fh:
        text = fh.read()
    rows = parse_rows(text)
    findings = []
    for row in rows:
        check_a1(row, tree, findings)
        check_a2(row, findings)
        check_a3(row, tree, findings)
        check_a4(row, tree, findings)
    check_a5(text, tree, findings)
    check_a6(rows, findings)
    return rows, findings


def main():
    tree = sys.argv[1] if len(sys.argv) > 1 else os.getcwd()
    reg = sys.argv[2] if len(sys.argv) > 2 else os.path.join(tree, "docs", "COMPATIBILITY_REGISTER.md")
    rows, findings = check(reg, tree)
    print("rows checked: %d" % len(rows))
    if findings:
        for aid, item, msg in findings:
            print("ASSERTION %s %s: %s" % (aid, item, msg))
        print("FAIL: %d finding(s)" % len(findings))
        return 1
    print("PASS: all rows satisfy A1-A6 and the row set is pinned")
    return 0


if __name__ == "__main__":
    sys.exit(main())