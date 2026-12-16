#!/usr/bin/env python3
"""Check the look-configuration module's values against the consumer rule.

Runs offline, reads only the tree it is pointed at, writes nothing, and exits
non-zero with one named line per failure so a CI job can paste the output.

The module is not registered in the Gradle build yet (wiring it edits pinned
foundation inputs), so this check is what holds the rules in its place, and it
runs in the plain Python check tier with no Gradle or Android SDK on the path.
Held here, enforced structurally rather than by convention: values only, no code,
scripts, tests or logic in the module, and every value carries a consumer comment
naming the file and anchor that reads it. The mapping of each colour to the
website's brand tokens is recorded in docs/decisions/0016 and checked at review;
this script does not check it.

RULE 1 - EVERY VALUE NAMES ITS CONSUMER:
every <bool>, <integer>, <color>, <dimen>, <string>, <style>, <item>,
<drawable>, <plurals>, <fraction>, <array>, <string-array>,
<integer-array> or <macro> item under config/src/main/res/**/values*/ carries at least
one consumer comment line above it, with no other value between, written

    <!-- consumer: <repo-relative path>#<anchor> -->

The named path must exist in the tree and the anchor text (at least 3 characters)
must occur in that file. The consumer must be something a build reads: a .kt,
.kts, .java or .xml file (lower case), not under docs/ or scripts/, not in a
hidden folder, not a test (a test/, androidTest/ or testFixtures/ folder, or a
file named ...Test or ...Tests), and not reached through a symlink; a document,
a script or this checker that only mentions the anchor cannot stand in for the
code that reads the value. A value with no consumer comment, or whose consumer
check fails, is a failure. values-night/ items are values too and carry their
own comments.

RULE 2 - THE MODULE HOLDS values*/ ONLY:
no code, scripts or tests inside config/, and no values smuggled in elsewhere:
allowed files are build.gradle.kts, gradle.properties, consumer-rules.pro,
src/main/AndroidManifest.xml and src/main/res/values*/*.xml (font/ gets its own
allowed dir when it arrives). A drawable or a raw XML with a colour is a value and
belongs in values/ with a consumer comment.

Also enforced, so a consumer claim cannot be forged or borrowed: a consumer path
must resolve INSIDE the tree and OUTSIDE config/ itself (a ".." that lands in docs/
or scripts/ is refused on the resolved path); a value after a comment on
the same line is still a value; a symlink under config/ is refused; a file that is
not UTF-8 is a failure, not a traceback; a line carries at most one value; a
consumer comment must be on a line BEFORE its value; and no consumer comment may
dangle with no value.

Usage: python3 scripts/check_config_consumers.py [--tree ROOT]
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

DEFAULT_TREE = Path(__file__).resolve().parents[1]
MODULE_RES = "config/src/main/res"
CONSUMER_RE = re.compile(r"<!--\s*consumer:\s*(\S+)#(\S+)\s*-->")
ITEM_ANY_RE = re.compile(r"<(bool|integer|color|dimen|string|style|item|drawable|plurals|fraction|array|string-array|integer-array|macro)\b")  # a value tag anywhere on the line
COMMENT_RE = re.compile(r"<!--.*?-->")
READER_SUFFIXES = {".kt", ".kts", ".java", ".xml"}
NOT_PRODUCT_DIRS = {"docs", "scripts"}
TEST_DIRS = {"test", "androidTest", "testFixtures"}
MIN_ANCHOR = 3
VALUE_DIR_RE = re.compile(r"^values(-[a-zA-Z0-9]+)?$")
ALLOWED_OUTSIDE_RES = {
    "build.gradle.kts",
    "gradle.properties",
    "consumer-rules.pro",
    "src/main/AndroidManifest.xml",
}


def is_one_level_values_file(rel: str) -> bool:
    """True for src/main/res/values/colors.xml or values-night/colors.xml ONLY.

    One level, the same shape RULE 1 scans: the directory must match VALUE_DIR_RE
    (a values_evil folder does not) and the file must sit directly inside it. A
    nested values/sub/bg.xml is a value smuggled past both rules' depth.
    """
    parts = rel.split("/")
    return (
        len(parts) == 5
        and parts[0] == "src" and parts[1] == "main" and parts[2] == "res"
        and VALUE_DIR_RE.match(parts[3]) is not None
        and parts[4].endswith(".xml")
    )


def value_text(line: str) -> str:
    """The line with its closed comments removed, and an unclosed one cut off.

    A value after a comment on the same line is still a value, so the value tests read this text;
    the consumer comment itself is still read from the original line.
    """
    text = COMMENT_RE.sub("", line)
    return text.split("<!--", 1)[0]


def read_utf8(path: Path, shown: str, out: list[str]) -> str | None:
    try:
        return path.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        out.append(f"{shown} is not valid UTF-8 (RULE 1)")
        return None


def failures(tree: Path) -> list[str]:
    out: list[str] = []
    res_root = tree / MODULE_RES
    if not res_root.is_dir():
        return [f"{MODULE_RES} is missing: :config has no values module (RULE 1: no values)"]

    # RULE 1 over every values*/ file
    for xml in sorted(res_root.glob("values*/*.xml")):
        pending: list[tuple[str, str]] = []
        xml_text = read_utf8(xml, str(xml.relative_to(tree)), out)
        if xml_text is None:
            continue
        for lineno, line in enumerate(xml_text.splitlines(), start=1):
            values = value_text(line)
            m = CONSUMER_RE.search(line)
            if m:
                if ITEM_ANY_RE.search(values):
                    out.append(
                        f"{xml.relative_to(tree)}:{lineno} a consumer comment must be "
                        f"on a line BEFORE the value, not on it (RULE 1)"
                    )
                pending.append((m.group(1), m.group(2)))
                continue
            if len(ITEM_ANY_RE.findall(values)) > 1:
                out.append(
                    f"{xml.relative_to(tree)}:{lineno} more than one value on a line: "
                    f"each value gets its own line with its own consumer comment "
                    f"(RULE 1)"
                )
                continue
            if ITEM_ANY_RE.search(values):
                if not pending:
                    name = "?"
                    nm = re.search(r'name="([^"]+)"', values)
                    if nm:
                        name = nm.group(1)
                    out.append(
                        f"{xml.relative_to(tree)}:{lineno} value '{name}' has no "
                        f"<!-- consumer: <path>#<anchor> --> comment (RULE 1)"
                    )
                else:
                    for path, anchor in pending:
                        consumer = (tree / path).resolve()
                        try:
                            consumer.relative_to(tree.resolve())
                        except ValueError:
                            out.append(
                                f"{xml.relative_to(tree)}:{lineno} consumer path "
                                f"'{path}' resolves outside the tree (RULE 1)"
                            )
                            continue
                        try:
                            consumer.relative_to((tree / "config").resolve())
                        except ValueError:
                            pass
                        else:
                            out.append(
                                f"{xml.relative_to(tree)}:{lineno} consumer path "
                                f"'{path}' is inside :config itself (RULE 1)"
                            )
                            continue
                        shown = f"{xml.relative_to(tree)}:{lineno} consumer path '{path}'"
                        if Path(os.path.normpath(tree.resolve() / path)) != consumer:
                            out.append(f"{shown} goes through a symlink (RULE 1)")
                            continue
                        parts = consumer.relative_to(tree.resolve()).parts
                        if (
                            consumer.suffix not in READER_SUFFIXES
                            or parts[0] in NOT_PRODUCT_DIRS
                            or any(p.startswith(".") for p in parts)
                        ):
                            out.append(
                                f"{shown} is not code or a resource that reads the value (RULE 1)"
                            )
                            continue
                        if TEST_DIRS.intersection(parts) or consumer.stem.endswith(("Test", "Tests")):
                            out.append(f"{shown} is a test (RULE 1)")
                            continue
                        if len(anchor) < MIN_ANCHOR:
                            out.append(f"{shown} anchor '{anchor}' is too short (RULE 1)")
                            continue
                        if not consumer.is_file():
                            out.append(
                                f"{xml.relative_to(tree)}:{lineno} consumer path "
                                f"'{path}' does not exist (RULE 1)"
                            )
                        elif (consumer_text := read_utf8(consumer, path, out)) is None:
                            continue
                        elif anchor not in consumer_text:
                            out.append(
                                f"{xml.relative_to(tree)}:{lineno} anchor '{anchor}' "
                                f"not found in {path} (RULE 1)"
                            )
                pending = []
        if pending:
            out.append(
                f"{xml.relative_to(tree)} consumer comment with no value after it "
                f"(RULE 1)"
            )

    # RULE 2 over the whole config/ folder
    module = tree / "config"
    if module.is_dir():
        for f in sorted(module.rglob("*")):
            if f.is_symlink():
                out.append(f"config/{f.relative_to(module).as_posix()} is a symlink (RULE 2)")
                continue
            if not f.is_file():
                continue
            rel = f.relative_to(module).as_posix()
            if is_one_level_values_file(rel):
                continue
            if rel in ALLOWED_OUTSIDE_RES:
                continue
            out.append(
                f"config/{rel} is not allowed: only values*/ xml ships here "
                f"(RULE 2: no code, scripts, tests, or values outside values*/)"
            )
    return out


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--tree", default=str(DEFAULT_TREE), help="repository root")
    args = ap.parse_args(argv)
    found = failures(Path(args.tree))
    for line in found:
        print("FAIL " + line)
    if found:
        print(f"FAIL config consumer check: {len(found)} failure(s)")
        return 1
    print("OK config consumer check: every value names a consumer; :config holds res/ only")
    return 0


if __name__ == "__main__":
    sys.exit(main())
