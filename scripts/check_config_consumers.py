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
every element directly inside <resources> in config/src/main/res/values*/*.xml
(<bool>, <integer>, <color>, <dimen>, <string>, <style>, <drawable>, <plurals>,
<fraction>, <array>, <macro> or any other resource type) carries at least one
consumer comment line above it, with no other value between, written

    <!-- consumer: <repo-relative path>#<anchor> -->

The named path must exist in the tree and the anchor text (at least 3 characters)
must occur in that file. The consumer must be something a build reads: a .kt,
.kts, .java or .xml file (lower case), not under docs/ or scripts/, not in a
hidden folder, not a test (a test/, androidTest/ or testFixtures/ folder, or a
file named ...Test or ...Tests), and not reached through a symlink; a document,
a script or this checker that only mentions the anchor cannot stand in for the
code that reads the value. A value with no consumer comment, or whose consumer
check fails, is a failure. values-night/ items are values too and carry their
own comments. The file is parsed as XML, so a value is found whatever line it
opens on (after the prolog, after a comment, or on the <resources> line), the
<item>s nested inside a <style>, <array> or <plurals> belong to that one value,
and a values file that is not well-formed XML with a <resources> root is a
failure.

RULE 2 - THE MODULE HOLDS values*/ ONLY:
no code, scripts or tests inside config/, and no values smuggled in elsewhere:
allowed files are build.gradle.kts, gradle.properties, consumer-rules.pro,
src/main/AndroidManifest.xml and src/main/res/values*/*.xml, where values* may
carry any number of qualifiers such as values-night-v27 (font/ gets its own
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
from collections import defaultdict
from pathlib import Path
from xml.parsers import expat

DEFAULT_TREE = Path(__file__).resolve().parents[1]
MODULE_RES = "config/src/main/res"
CONSUMER_RE = re.compile(r"\s*consumer:\s*(\S+)#(\S+)\s*")  # the text inside <!-- -->
READER_SUFFIXES = {".kt", ".kts", ".java", ".xml"}
NOT_PRODUCT_DIRS = {"docs", "scripts"}
TEST_DIRS = {"test", "androidTest", "testFixtures"}
MIN_ANCHOR = 3
VALUE_DIR_RE = re.compile(r"^values(-[a-zA-Z0-9]+)*$")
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


def read_values(
    xml: Path,
) -> tuple[dict[int, list[str]], dict[int, list[tuple[str, str]]]]:
    """Top-level resource names and consumer comments, each keyed by source line.

    Every direct child of <resources> is a value, keyed by the line its start tag
    opens on; elements nested deeper (a <style>'s <item>s) belong to that value.
    A consumer comment is keyed by the line it ends on, so a multi-line comment
    must finish before its value's line. Raises ExpatError or ValueError when
    the file is not well-formed XML with a <resources> root.
    """
    parser = expat.ParserCreate()
    values: dict[int, list[str]] = defaultdict(list)
    comments: dict[int, list[tuple[str, str]]] = defaultdict(list)
    depth = 0

    def start_element(tag: str, attributes: dict[str, str]) -> None:
        nonlocal depth
        if depth == 0 and tag != "resources":
            raise ValueError("expected a <resources> root element")
        if depth == 1:
            values[parser.CurrentLineNumber].append(attributes.get("name", tag))
        depth += 1

    def end_element(tag: str) -> None:
        nonlocal depth
        depth -= 1

    def read_comment(text: str) -> None:
        if depth == 1 and (match := CONSUMER_RE.fullmatch(text)):
            end_line = parser.CurrentLineNumber + text.count("\n")
            comments[end_line].append((match[1], match[2]))

    parser.StartElementHandler = start_element
    parser.EndElementHandler = end_element
    parser.CommentHandler = read_comment
    with xml.open("rb") as source:
        parser.ParseFile(source)
    return values, comments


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
        relative = xml.relative_to(tree)
        if read_utf8(xml, str(relative), out) is None:
            continue
        try:
            values, comments = read_values(xml)
        except (expat.ExpatError, ValueError, OSError, LookupError) as error:
            out.append(f"{relative} invalid values XML: {error} (RULE 1)")
            continue
        pending: list[tuple[str, str]] = []
        for lineno in sorted(values.keys() | comments.keys()):
            names = values.get(lineno)
            comments_here = comments.get(lineno, [])
            if not names:
                pending.extend(comments_here)
                continue
            if comments_here:
                out.append(
                    f"{relative}:{lineno} a consumer comment must be "
                    f"on a line BEFORE the value, not on it (RULE 1)"
                )
                pending = []
                continue
            if len(names) > 1:
                out.append(
                    f"{relative}:{lineno} more than one value on a line: "
                    f"each value gets its own line with its own consumer comment "
                    f"(RULE 1)"
                )
                pending = []
                continue
            if not pending:
                out.append(
                    f"{relative}:{lineno} value '{names[0]}' has no "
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
