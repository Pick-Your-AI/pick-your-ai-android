"""Red-case suite for scripts/check_incident_runbook.py.

Each red case edits a COPY of the runbook (or the checker's table) in a temp dir
and is watched to fire once. B5 is the systematic probe: for every cited line it
substitutes every OTHER number that appears on that line in turn and asserts the
checker catches each, with 0 misses. The real runbook passes; no break is committed.
"""

import importlib.util
import re
import shutil
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("runbook_check", ROOT / "scripts" / "check_incident_runbook.py")
assert spec is not None and spec.loader is not None
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

RUNBOOK_REL = "docs/INCIDENT_AND_RESTORE_RUNBOOKS.md"


def _copy_tree(dst: Path) -> None:
    """Copy the runbook + checker + the cited source files into a temp tree."""
    shutil.copytree(ROOT, dst, ignore=shutil.ignore_patterns(".git", "__pycache__"),
                    dirs_exist_ok=True)


def _runbook_text(dst: Path) -> str:
    return (dst / RUNBOOK_REL).read_text(encoding="utf-8")


class RealRunbookPassesTest(unittest.TestCase):
    def test_real_runbook_passes_all_checks(self):
        total = 0
        total += check.check_label_value(ROOT)
        total += check.check_qualitative(ROOT)
        total += check.check_runbook_citations(ROOT, _runbook_text(ROOT))
        total += check.check_doc_values(ROOT, _runbook_text(ROOT))
        total += check.check_sections(_runbook_text(ROOT))
        total += check.check_counts_recomputed(ROOT, _runbook_text(ROOT))
        # Exact count: a check that silently returns 0 cannot pass.
        self.assertEqual(73, total)


class EvidenceTest(unittest.TestCase):
    def test_both_range_endpoints_must_resolve_in_order(self):
        text = _runbook_text(ROOT)
        for citation in ("PreviewCatalogPinResolver.kt:59-61", ":36-39"):
            for span in ("0-1", "39-36", "36-99999", "36-"):
                with self.subTest(citation=citation, span=span):
                    broken = text.replace(citation, citation.split(":")[0] + ":" + span)
                    self.assertNotEqual(text, broken)
                    with self.assertRaises(check.RunbookCheckFailure):
                        check.check_runbook_citations(ROOT, broken)

    def test_alias_cannot_replace_a_lost_range(self):
        text = _runbook_text(ROOT)
        broken = text.replace("FrozenDeploymentManifest.kt:14-16", "FrozenDeploymentManifest.kt:18-20")
        with self.assertRaisesRegex(check.RunbookCheckFailure, "expected at least"):
            check.check_runbook_citations(ROOT, broken)

    def test_relative_citations_need_a_local_source(self):
        text = _runbook_text(ROOT)
        for suffix in ("\n\nSee `:18`.", "\n- New item `:18`."):
            with self.subTest(suffix=suffix), self.assertRaises(check.RunbookCheckFailure):
                check.check_runbook_citations(ROOT, text + suffix)

    def test_relative_citations_stay_in_plus_bullets_and_parenthesized_items(self):
        text = _runbook_text(ROOT)
        for first, second in (("+", "+"), ("1)", "2)")):
            item = f"{text}\n\n{first} Source at `preview/build.gradle.kts:18`."
            with self.subTest(marker=second):
                check.check_runbook_citations(ROOT, item + "\n   Same item at `:19`.")
                with self.assertRaisesRegex(check.RunbookCheckFailure, "relative citation has no source"):
                    check.check_runbook_citations(ROOT, item + f"\n{second} New item at `:19`.")

    def test_citation_ranges_reject_trailing_text(self):
        text = _runbook_text(ROOT)
        for span in ("18-19x", "18-19.1", "18.9", "18-19:20", "18-19/20", "18-19-20"):
            for citation in (f"`preview/build.gradle.kts:{span}`", f"preview/build.gradle.kts:{span}"):
                with self.subTest(citation=citation):
                    with self.assertRaisesRegex(check.RunbookCheckFailure, "invalid line range"):
                        check.check_runbook_citations(ROOT, f"{text}\n\nSource at {citation}.")
        broken = text.replace("PreviewCatalogPinResolver.kt:59-61", "PreviewCatalogPinResolver.kt:59-61abc")
        with self.assertRaisesRegex(check.RunbookCheckFailure, "invalid line range"):
            check.check_runbook_citations(ROOT, broken)
        for ending in (".", ",", ");", "**"):
            with self.subTest(ending=ending):
                check.check_runbook_citations(
                    ROOT, f"{text}\n\nSource at preview/build.gradle.kts:18-19{ending}")

    def test_backticks_pair_in_order_across_a_wrapped_block(self):
        text = _runbook_text(ROOT)
        source = "\n\nSource at `preview/build.gradle.kts:18`"
        check.check_runbook_citations(ROOT, f"{text}\n\n`OK`:0 means `pass`.")
        for tail in (" with `a`/foo:1 and `:99999`.", "; `wrapped\ncode` then `preview/build.gradle.kts:99999`."):
            with self.subTest(tail=tail), self.assertRaises(check.RunbookCheckFailure):
                check.check_runbook_citations(ROOT, text + source + tail)

    def test_sdk_values_and_their_exact_source_lines_are_required(self):
        text = _runbook_text(ROOT)
        for label, value, line in (("minSdk", 26, 18), ("targetSdk", 35, 19)):
            claim = f"{label} {value} (`preview/build.gradle.kts:{line}`)"
            self.assertIn(claim, text)
            for replacement in ("", claim.replace(str(value), str(value + 1)),
                                claim.replace(f":{line}", ":15")):
                with self.subTest(label=label, replacement=replacement):
                    with self.assertRaises(check.RunbookCheckFailure):
                        check.check_doc_values(ROOT, text.replace(claim, replacement))

    def test_changed_sdk_source_fails_even_with_unchanged_runbook(self):
        rel = "preview/build.gradle.kts"
        original = (ROOT / rel).read_text(encoding="utf-8")
        for label, value in (("minSdk", 26), ("targetSdk", 35)):
            with self.subTest(label=label), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / rel
                path.parent.mkdir()
                assignment = f"{label} = {value}"
                for mutant in (f"{label} = {value + 1}", f"// {assignment}", f"{assignment} + 1"):
                    changed = original.replace(assignment, mutant)
                    self.assertNotEqual(original, changed)
                    path.write_text(changed, encoding="utf-8")
                    with self.assertRaisesRegex(check.RunbookCheckFailure, label):
                        check.check_label_value(Path(tmp))

    def test_sdk_values_inside_gradle_block_comments_do_not_count(self):
        rel = "preview/build.gradle.kts"
        rows = [(rel, 18, "minSdk", "26"), (rel, 19, "targetSdk", "35")]
        assignments = "    minSdk = 26\n    targetSdk = 35\n"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / rel
            source.parent.mkdir()
            source.write_text("\n" * 15 + 'val marker = "/*"\n/* Closed note */\n' + assignments,
                              encoding="utf-8")
            self.assertEqual(check.check_label_value(root, rows), 2)
            for comment in ("/* Example", "/* Example with a /* nested note */"):
                source.write_text("\n" * 16 + comment + "\n" + assignments + "*/\n", encoding="utf-8")
                for row in rows:
                    with self.subTest(comment=comment, label=row[2]):
                        with self.assertRaisesRegex(check.RunbookCheckFailure, row[2]):
                            check.check_label_value(root, [row])

    def test_sdk_values_after_or_inside_kotlin_strings(self):
        rel = "preview/build.gradle.kts"
        rows = [(rel, 18, "minSdk", "26")]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / rel
            source.parent.mkdir()
            for prefix, is_code in (
                    ('val a = """x""""; val b = "/*"', True),
                    ('val s = "${"/*"}"', True),
                    ('val s = "\\"/*" // it\'s /* fine', True),
                    ("val c = '\"'; android {", True),
                    ('val s = """', False),
                    ('val s = """${"/*"}', False)):
                source.write_text("\n" * 16 + prefix + "\n    minSdk = 26\n", encoding="utf-8")
                with self.subTest(prefix=prefix):
                    if is_code:
                        self.assertEqual(check.check_label_value(root, rows), 1)
                    else:
                        with self.assertRaisesRegex(check.RunbookCheckFailure, "minSdk"):
                            check.check_label_value(root, rows)


class RedCaseTest(unittest.TestCase):
    """Each case fires its specific check once, on a copy, never the real files."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="runbook-red-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        _copy_tree(self.tmp)

    def test_b1_wrong_cited_line_number_is_caught(self):
        # Change a cited line number in the runbook to an out-of-range value.
        text = _runbook_text(self.tmp)
        broken = text.replace("LocalDraftStore.kt:292", "LocalDraftStore.kt:99999")
        self.assertNotEqual(text, broken, "break did not apply")
        (self.tmp / RUNBOOK_REL).write_text(broken, encoding="utf-8")
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b2_wrong_claimed_count_is_caught(self):
        # Change the runbook's claimed MAX_HISTORY count to a wrong value.
        text = _runbook_text(self.tmp)
        broken = text.replace("MAX_HISTORY = 128", "MAX_HISTORY = 129")
        self.assertNotEqual(text, broken, "break did not apply")
        (self.tmp / RUNBOOK_REL).write_text(broken, encoding="utf-8")
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_counts_recomputed(self.tmp, broken)

    def test_b3_citation_outside_approved_file_set_is_caught(self):
        # Add a citation to a file outside the approved set.
        text = _runbook_text(self.tmp)
        broken = text + "\nSee contracts/v1/SECRET_FILE.kt:1 for details.\n"
        (self.tmp / RUNBOOK_REL).write_text(broken, encoding="utf-8")
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b4_missing_required_section_is_caught(self):
        # Remove a required section heading.
        text = _runbook_text(self.tmp)
        broken = text.replace("## 5. Owner questions", "## 5. Removed")
        self.assertNotEqual(text, broken, "break did not apply")
        (self.tmp / RUNBOOK_REL).write_text(broken, encoding="utf-8")
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_sections(broken)

    def test_b5_systematic_probe_substitute_every_other_number_on_each_cited_line(self):
        # For every label-with-value row, read the cited source line, find every
        # OTHER number on that line, substitute it into the row's value, and assert
        # the checker catches each. 0 misses required.
        misses = []
        probes = 0
        for rel, lineno, label, value in check.LABEL_VALUE_ROWS:
            line = (self.tmp / rel).read_text(encoding="utf-8").splitlines()[lineno - 1]
            # Digit-groups (not whole underscore-separated literals) so a value like
            # 1_048_576 also yields its component numbers as substitute-able candidates.
            numbers = re.findall(r"[0-9]+", line)
            others = [n for n in numbers if n != value]
            # Always include a perturbation so the probe is never vacuous.
            perturb = value[:-1] + str(int(value[-1]) + 1) if value[-1].isdigit() else value + "1"
            candidates = others + [perturb]
            for mutant in candidates:
                if mutant == value:
                    continue
                probes += 1
                mutant_rows = [(rel, lineno, label, mutant)]
                try:
                    check.check_label_value(self.tmp, mutant_rows)
                except check.RunbookCheckFailure:
                    continue  # caught
                misses.append((rel, lineno, label, value, mutant))
        print(f"B5 systematic probe: tried {probes}, missed {len(misses)}")
        self.assertEqual(0, len(misses), f"B5 misses: {misses}")
        self.assertGreater(probes, 0, "B5 probe was vacuous (no substitutions generated)")

    def test_b8_runbook_that_lost_its_citations_is_caught(self):
        # A runbook whose citations are all replaced still resolves nothing and
        # fails nothing; the floor is what turns that silence into a failure.
        text = _runbook_text(self.tmp)
        broken = re.sub(r"`[A-Za-z0-9_./-]+:\d+(?:-\d+)?`", "`source`", text)
        self.assertLess(len(broken), len(text), "break did not apply")
        (self.tmp / RUNBOOK_REL).write_text(broken, encoding="utf-8")
        check.check_runbook_citations(ROOT, text)          # green: the real runbook
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b7_runbook_value_contradicting_its_cited_line_is_caught(self):
        # The runbook says versionCode 2 while preview/build.gradle.kts:20 says 1.
        # The pin table alone cannot see this; check_doc_values must.
        text = _runbook_text(self.tmp)
        broken = text.replace("(versionCode 1,", "(versionCode 2,", 1)
        self.assertNotEqual(text, broken, "break did not apply")
        (self.tmp / RUNBOOK_REL).write_text(broken, encoding="utf-8")
        # Green side first: the real runbook states the cited value.
        check.check_doc_values(ROOT, text)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_doc_values(self.tmp, broken)

    def test_b6_qualitative_substring_not_on_cited_line_is_caught(self):
        # A qualitative row whose required substring is NOT on its cited line
        # must fail check_qualitative. Watched red once on a copy.
        rel, lineno, good = check.QUALITATIVE_ROWS[0]
        line = (self.tmp / rel).read_text(encoding="utf-8").splitlines()[lineno - 1]
        absent = good + "_ZZZ_NOT_ON_LINE"
        self.assertNotIn(absent, line, "sanity: the absent substring must not be on the cited line")
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_qualitative(self.tmp, [(rel, lineno, absent)])


if __name__ == "__main__":
    unittest.main()