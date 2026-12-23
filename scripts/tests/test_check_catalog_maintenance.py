"""Red-case suite for scripts/check_catalog_maintenance.py.

Each red case edits a COPY of the runbook (or the checker's table) in a temp dir and is
watched to fire once. B5 is the systematic probe: for every label-with-value row it
substitutes every OTHER number that appears on that line in turn and asserts the checker
catches each, with 0 misses. The real runbook passes; no break is committed.
"""

import importlib.util
import re
import shutil
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("catalog_check", ROOT / "scripts" / "check_catalog_maintenance.py")
assert spec is not None and spec.loader is not None
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

RUNBOOK_REL = "docs/CATALOG_MAINTENANCE_RUNBOOK.md"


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
        total += check.check_absence_statements(_runbook_text(ROOT))
        total += check.check_owner_questions(_runbook_text(ROOT))
        # Exact count: a check that silently returns 0 cannot pass.
        self.assertEqual(69, total)


class RedCaseTest(unittest.TestCase):
    """Each case fires its specific check once, on a copy, never the real files."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="catalog-red-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        _copy_tree(self.tmp)

    def _write(self, text: str) -> None:
        (self.tmp / RUNBOOK_REL).write_text(text, encoding="utf-8")

    def test_b1_wrong_cited_line_number_is_caught(self):
        # Change a cited line number in the runbook to an out-of-range value.
        text = _runbook_text(self.tmp)
        broken = text.replace("modules.toml:39", "modules.toml:99999")
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b2_wrong_claimed_count_is_caught(self):
        # Change the runbook's claimed MAX_BYTES count to a wrong value.
        text = _runbook_text(self.tmp)
        broken = text.replace("MAX_BYTES = 1_048_576", "MAX_BYTES = 1_048_577")
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_counts_recomputed(self.tmp, broken)

    def test_b3_citation_outside_approved_file_set_is_caught(self):
        # Add a citation to a file outside the approved set.
        text = _runbook_text(self.tmp)
        broken = text + "\nSee contracts/v1/SECRET_FILE.kt:1 for details.\n"
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b4_missing_required_section_is_caught(self):
        # Remove a required section heading.
        text = _runbook_text(self.tmp)
        broken = text.replace("## 7. Owner questions", "## 7. Removed")
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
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

    def test_b6_qualitative_substring_not_on_cited_line_is_caught(self):
        # A qualitative row whose required substring is NOT on its cited line
        # must fail check_qualitative. Watched red once on a copy.
        rel, lineno, good = check.QUALITATIVE_ROWS[0]
        line = (self.tmp / rel).read_text(encoding="utf-8").splitlines()[lineno - 1]
        absent = good + "_ZZZ_NOT_ON_LINE"
        self.assertNotIn(absent, line, "sanity: the absent substring must not be on the cited line")
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_qualitative(self.tmp, [(rel, lineno, absent)])

    def test_b7_runbook_value_contradicting_its_cited_line_is_caught(self):
        # The runbook says MAX_BYTES 2_048_576 while PreviewCatalogPinResolver.kt:88
        # says 1_048_576. The pin table alone cannot see this; check_doc_values must.
        text = _runbook_text(self.tmp)
        broken = text.replace("MAX_BYTES = 1_048_576", "MAX_BYTES = 2_048_576", 1)
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        # Green side first: the real runbook states the cited value.
        check.check_doc_values(ROOT, text)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_doc_values(self.tmp, broken)

    def test_b8_runbook_that_lost_its_citations_is_caught(self):
        # A runbook whose citations are all replaced still resolves nothing and
        # fails nothing; the floor is what turns that silence into a failure.
        text = _runbook_text(self.tmp)
        # Strip named and bare references alike, so no other check fires before the floor.
        broken = check.REFERENCE_PATTERN.sub("source", text)
        self.assertLess(len(broken), len(text), "break did not apply")
        self._write(broken)
        check.check_runbook_citations(ROOT, text)          # green: the real runbook
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b9_absence_statement_or_search_name_removed_is_caught(self):
        # The retraction/audit sections must name their search. Drop the grep token.
        text = _runbook_text(self.tmp)
        broken = text.replace("grep -rniE", "searched for")
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_absence_statements(broken)

    def test_b10_owner_question_missing_its_options_is_caught(self):
        # Q1 must list at least two options. Drop its (b) marker (the first "(b)"
        # in the runbook is Q1's; sections 1-6 use no (a)/(b) markers).
        text = _runbook_text(self.tmp)
        broken = text.replace("(b)", "(x)", 1)
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_owner_questions(broken)

    def test_b11_citation_to_unapproved_file_outside_known_folders_is_caught(self):
        # A file citation outside core/, preview/, docs/, scripts/ and contracts/ must still
        # be checked against the approved set, not skipped.
        text = _runbook_text(self.tmp)
        broken = text + "\nSee README.md:1 for details.\n"
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b15_citation_to_an_extensionless_or_unlisted_real_file_is_caught(self):
        # A real file with no known folder and no listed suffix must reach the approved-set check too.
        text = _runbook_text(self.tmp)
        for name in ("LICENSE", "gradlew", "gradle.properties", "requirements-contracts.txt"):
            (self.tmp / name).write_text("line one\n", encoding="utf-8")
            broken = text + f"\nSee {name}:1 for details.\n"
            with self.subTest(name=name), self.assertRaises(check.RunbookCheckFailure):
                check.check_runbook_citations(self.tmp, broken)

    def test_b15b_a_word_before_a_colon_that_is_no_file_is_not_a_citation(self):
        text = _runbook_text(self.tmp)
        self.assertEqual(check.check_runbook_citations(self.tmp, text),
                         check.check_runbook_citations(self.tmp, text + "\nNote:1 and step:2 are prose.\n"))

    def test_b16_a_citation_moved_to_another_line_is_caught(self):
        # Both lines exist and are in approved files; only the pinned set can tell they are wrong.
        text = _runbook_text(self.tmp)
        for old, new in (("modules.toml:39", "modules.toml:12"),
                         ("PreviewDraftAnalysis.kt:106", "PreviewDraftAnalysis.kt:20")):
            self.assertIn(old, text)
            with self.subTest(old=old), self.assertRaisesRegex(check.RunbookCheckFailure, "not a pinned row"):
                check.check_runbook_citations(self.tmp, text.replace(old, new))

    def test_b16b_a_pinned_row_that_is_never_cited_is_caught(self):
        text = _runbook_text(self.tmp)
        pinned = [(f, n) for f, n, *_ in check.QUALITATIVE_ROWS + check.LABEL_VALUE_ROWS]
        pinned.append(("docs/EVIDENCE_POLICY.md", 1))
        with self.assertRaisesRegex(check.RunbookCheckFailure, "never cited"):
            check.check_runbook_citations(self.tmp, text, pinned=pinned)

    def test_b12_range_end_out_of_bounds_is_caught(self):
        # The end of a cited range must resolve, not only its start.
        text = _runbook_text(self.tmp)
        broken = text.replace("EvidencePresentationPolicy.kt:46-51", "EvidencePresentationPolicy.kt:46-99999", 1)
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b13_bare_reference_out_of_bounds_is_caught(self):
        # A bare ':N' continues the file named before it and must resolve there.
        text = _runbook_text(self.tmp)
        broken = text.replace("VerifiedArtifactCache.kt:62 and :103", "VerifiedArtifactCache.kt:62 and :99999", 1)
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaises(check.RunbookCheckFailure):
            check.check_runbook_citations(self.tmp, broken)

    def test_b14_runbook_one_named_citation_short_of_the_floor_is_caught(self):
        # Dropping exactly one counted citation (a line number, not the file name) must fall
        # below MIN_CITATIONS; nothing else in the runbook changes.
        text = _runbook_text(self.tmp)
        broken = text.replace("modules.toml:39", "modules.toml", 1)
        self.assertNotEqual(text, broken, "break did not apply")
        self._write(broken)
        with self.assertRaisesRegex(check.RunbookCheckFailure, "expected at least"):
            check.check_runbook_citations(self.tmp, broken)


if __name__ == "__main__":
    unittest.main()
