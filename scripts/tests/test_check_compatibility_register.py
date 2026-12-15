#!/usr/bin/env python3
"""test_check_compatibility_register.py - red/green tests for the register checker.

Stdlib only. Python 3.12 compatible (no 3.13+ features).

Each red case edits a COPY (the register in a temp dir, or a frozen file in a temp
tree) and never the real files. A red case PASSES only when the checker fires on
ITS OWN assertion for ITS OWN row, so a case cannot pass because something else fired.
"""
import importlib.util
import os
import shutil
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TREE = os.path.abspath(os.path.join(HERE, "..", ".."))
CHECKER = os.path.join(TREE, "scripts", "check_compatibility_register.py")
REGISTER = os.path.join(TREE, "docs", "COMPATIBILITY_REGISTER.md")

_spec = importlib.util.spec_from_file_location("chk", CHECKER)
chk = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(chk)


def load_register():
    with open(REGISTER, encoding="utf-8") as fh:
        return fh.read()


def run_on_copy(mutate):
    """Copy the register to a temp file, apply mutate, run check, return (rows, findings)."""
    tmp = tempfile.mkdtemp()
    try:
        path = os.path.join(tmp, "REGISTER.md")
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(mutate(load_register()))
        rows, findings = chk.check(path, TREE)
        return rows, findings
    finally:
        shutil.rmtree(tmp)


class TestChecker(unittest.TestCase):
    def assert_fired(self, findings, assertion, item, ignore=()):
        """Assert exactly one finding with this (assertion, item) pair, and nothing else.

        [ignore] names assertions this case is not about: the A3 red case builds a
        one-row synthetic register, whose other rows are legitimately absent, so A6
        (the pinned row set) has nothing to say about it.
        """
        hit = [f for f in findings if f[0] == assertion and f[1] == item]
        others = [f for f in findings if not (f[0] == assertion and f[1] == item)
                  and f[0] not in ignore]
        self.assertTrue(hit, "expected %s on %r, got %s" % (assertion, item, findings))
        self.assertEqual(others, [], "unexpected other findings: %s" % others)
        return hit[0]

    def test_real_register_passes(self):
        rows, findings = chk.check(REGISTER, TREE)
        self.assertEqual(len(rows), 16, "expected 16 rows, got %d" % len(rows))
        self.assertEqual(findings, [], "real register should pass, got %s" % findings)

    def test_red_1_gradle_value_wrong(self):
        # RED CASE 1 (A1): Gradle row says 8.11.2 but gradle-wrapper.properties:4 says 8.11.1
        def mutate(text):
            return text.replace("| Gradle distribution | 8.11.1 |",
                                "| Gradle distribution | 8.11.2 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Gradle distribution")
        print("  RED 1 fired: %s" % fired[2])

    def test_red_2_owner_deleted(self):
        # RED CASE 2 (A2): owner role deleted from the Gradle row
        def mutate(text):
            return text.replace("| repository maintainer |", "|  |", 1)
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A2", "Gradle distribution")
        print("  RED 2 fired: %s" % fired[2])

    def test_red_3_absent_path(self):
        # RED CASE 3 (A4): the Gradle row repointed at a nonexistent file
        def mutate(text):
            return text.replace("gradle/wrapper/gradle-wrapper.properties:4",
                                "gradle/wrapper/does-not-exist.properties:4")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A4", "Gradle distribution")
        print("  RED 3 fired: %s" % fired[2])

    def test_red_4_wrong_computed_count(self):
        # RED CASE 4 (A1): lockfile entry count wrong (37 instead of the real 36)
        def mutate(text):
            return text.replace("36 locked dependency entries",
                                "37 locked dependency entries")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Gradle lockfile")
        print("  RED 4 fired: %s" % fired[2])

    def test_red_5_jvm_multi_value_one_wrong(self):
        # RED CASE 5 (A1): the JVM toolchain row was split into one-claim rows, so the
        # "Java release" row now carries only "17". Change it to 11. With all-token
        # matching and standalone-number matching, the missing "11" must fire on the
        # "Java release" row only; "21" and "JVM_17" live on their own rows and stay green.
        def mutate(text):
            return text.replace("| Java release | 17 |", "| Java release | 11 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Java release")
        print("  RED 5 fired: %s" % fired[2])

    def test_red_6_frozen_file_changed(self):
        # RED CASE 6 (A3): a cited frozen contract file's on-disk SHA-256 no longer
        # matches the import manifest. Build a temp tree with the real manifest and
        # UPSTREAM sums, corrupt one frozen file, and point a frozen row at it.
        tmp = tempfile.mkdtemp()
        try:
            cv1 = os.path.join(tmp, "contracts", "v1")
            os.makedirs(os.path.join(cv1, "docs"))
            shutil.copyfile(os.path.join(TREE, "contracts", "v1", "IMPORT_MANIFEST.json"),
                            os.path.join(cv1, "IMPORT_MANIFEST.json"))
            shutil.copyfile(os.path.join(TREE, "contracts", "v1", "UPSTREAM_SHA256SUMS"),
                            os.path.join(cv1, "UPSTREAM_SHA256SUMS"))
            target = os.path.join(cv1, "docs", "IMPLEMENTATION_AGENTS.md")
            shutil.copyfile(os.path.join(TREE, "contracts", "v1", "docs", "IMPLEMENTATION_AGENTS.md"),
                            target)
            with open(target, "ab") as fh:
                fh.write(b"\n<!-- corrupted for the red case -->\n")
            register = (
                "# Compatibility register\n\n"
                "| Item | Current value | Source | Owner role | Review trigger | Status |\n"
                "| --- | --- | --- | --- | --- | --- |\n"
                "| Frozen shared contracts | v1; contract_version 1.0.0; 43 files in the import manifest "
                "| contracts/v1/docs/IMPLEMENTATION_AGENTS.md "
                "| contract lane owner | contract semantics change through the research contract lane "
                "| measured |\n"
            )
            reg_path = os.path.join(tmp, "REGISTER.md")
            with open(reg_path, "w", encoding="utf-8") as fh:
                fh.write(register)
            rows, findings = chk.check(reg_path, tmp)
            fired = self.assert_fired(findings, "A3", "Frozen shared contracts", ignore=("A6",))
            print("  RED 6 fired: %s" % fired[2])
        finally:
            shutil.rmtree(tmp)

    def test_red_7_jvm_enum_value_wrong(self):
        # RED CASE 7 (A1): the "Kotlin jvmTarget" row's enum value changed. JVM_17 ->
        # JVM_11. JVM_17 is a short enum constant captured as a claimed token, so the
        # missing "JVM_11" must fire on the "Kotlin jvmTarget" row only; the toolchain
        # and release rows carry their own values and stay green.
        def mutate(text):
            return text.replace("| Kotlin jvmTarget | JVM_17 |", "| Kotlin jvmTarget | JVM_11 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Kotlin jvmTarget")
        print("  RED 7 fired: %s" % fired[2])

    def test_red_8_toolchain_value_wrong(self):
        # RED CASE 8 (A1): the "JVM toolchain" row's value changed 21 -> 17. This is the
        # case that slipped before the row was split: "17" appears in core/build.gradle.kts
        # only inside the enum constant JVM_17 on line 2, so standalone-number matching
        # must reject it. The toolchain row cites line 2; "17" is not standalone there, so
        # it fires on the "JVM toolchain" row only while the release row (line 3) stays green.
        def mutate(text):
            return text.replace("| JVM toolchain | 21 |", "| JVM toolchain | 17 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "JVM toolchain")
        print("  RED 8 fired: %s" % fired[2])

    def test_red_9_manifest_file_count_wrong(self):
        # RED CASE 9 (A1): the frozen row's import-manifest file count changed 43 -> 44.
        # The count is computed from the whole manifest, not read off a cited line, so the
        # row's ":3" citation cannot hide it: compute_value counts 43 files, the row claims
        # 44, and the mismatch fires on the "Frozen shared contracts" row only.
        def mutate(text):
            return text.replace("43 files in the import manifest",
                                "44 files in the import manifest")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Frozen shared contracts")
        print("  RED 9 fired: %s" % fired[2])

    def test_red_10_policy_date_wrong(self):
        # RED CASE 10 (A5): a prose policy date moved from 2026-08-31 to 2026-09-30.
        # A1 never saw this: dates were stripped from the claim tokens, so the one claim
        # in the register that can cost a release was the one claim nothing checked.
        def mutate(text):
            return text.replace("since 2026-08-31", "since 2026-09-30")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A5", "docs/PLAY_POLICY_REGISTER.md:34")
        print("  RED 10 fired: %s" % fired[2])

    def test_red_11_row_deleted(self):
        # RED CASE 11 (A6): a whole obligation row removed. Before the pin, the checker
        # reported "rows checked: 15" and passed: a register that exists so no
        # obligation is forgotten could lose one silently.
        def mutate(text):
            return "\n".join(l for l in text.split("\n") if "Android Gradle Plugin" not in l)
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A6", "Android Gradle Plugin")
        print("  RED 11 fired: %s" % fired[2])

    def test_red_12_qualified_value_substituted(self):
        # RED CASE 12 (A7): a qualified value swapped for another number on the same
        # cited lines. `SDK 35` -> `SDK 26` passes a bare-token check, because 26 is
        # on that line too; it fails once the label has to sit before the number.
        def mutate(text):
            return text.replace("| SDK 35 |", "| SDK 26 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A7", "compileSdk and targetSdk")
        print("  RED 12 fired: %s" % fired[2])

    def test_red_13_boolean_flag_flipped(self):
        # RED CASE 13 (A7): the row that used to say "enabled; 2,630 lines" claimed a
        # word nothing read. As `verify-metadata=false` it must be refuted by the line
        # that turns verification on.
        def mutate(text):
            return text.replace("verify-metadata=true", "verify-metadata=false")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A7", "Strict dependency verification")
        print("  RED 13 fired: %s" % fired[2])

    def test_red_14_access_date_substituted(self):
        # RED CASE 14 (A8): the access date is the freshness signal the cadence exists
        # to maintain, and it was the one date no check read.
        def mutate(text):
            return text.replace("accessed 2026-10-19", "accessed 2023-10-19")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A8", "Platform policy obligations")
        print("  RED 14 fired: %s" % fired[2])

    def test_red_15_component_count_wrong(self):
        # RED CASE 15 (A1): the strict-verification row's component count is the only
        # claim that reads a whole 2,630-line file. 360 -> 361 must fire: if the
        # components computation is removed, nothing computes the count and this case
        # goes green, which is why test_components_are_computed exists beside it.
        def mutate(text):
            return text.replace("360 components", "361 components")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Strict dependency verification")
        print("  RED 15 fired: %s" % fired[2])

    def test_red_16_widened_citation_refused(self):
        # RED CASE 16 (A1): a citation widened to a block is not proof for a value.
        # `gradle-wrapper.properties:4` states 8.11.1; `:1-7` states it too, but the
        # citation then also covers every neighbour, so a substituted value hides in
        # the block. A value has one home line, so the row must cite that line.
        def mutate(text):
            return text.replace("gradle/wrapper/gradle-wrapper.properties:4",
                                "gradle/wrapper/gradle-wrapper.properties:1-7")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "Gradle distribution")
        self.assertIn("cite the line, not the block", fired[2])
        print("  RED 16 fired: %s" % fired[2])

    def test_red_17_widened_citation_hides_a_substitution(self):
        # RED CASE 17 (A1): the review's class, on a row whose neighbour line holds the
        # substituted number. `JVM toolchain` 21 -> 17 cited `build.gradle.kts:1-3`:
        # line 3 states 17, and the joined blob accepted it.
        def mutate(text):
            return text.replace("| JVM toolchain | 21 | core/build.gradle.kts:2 |",
                                "| JVM toolchain | 17 | core/build.gradle.kts:1-3 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A1", "JVM toolchain")
        print("  RED 17 fired: %s" % fired[2])

    def test_red_18_label_wrong_on_the_cited_line(self):
        # RED CASE 18 (A7): the number is on the cited line, the label is not. `SDK 21`
        # against `build.gradle.kts:2` holds 21, so A1 must stay green and only the
        # qualifier check may fire.
        def mutate(text):
            return text.replace("| JVM toolchain | 21 | core/build.gradle.kts:2 |",
                                "| JVM toolchain | SDK 21 | core/build.gradle.kts:2 |")
        rows, findings = run_on_copy(mutate)
        fired = self.assert_fired(findings, "A7", "JVM toolchain")
        print("  RED 18 fired: %s" % fired[2])

    def test_red_19_label_and_value_on_different_lines(self):
        # RED CASE 19 (A7): a label on one cited line and its value on the next. The
        # joined blob used to match across the line break, which is how a widened
        # citation survived; the qualifier must sit on the SAME line as its value.
        tmp = tempfile.mkdtemp()
        try:
            os.makedirs(os.path.join(tmp, "docs"))
            with open(os.path.join(tmp, "docs", "x.md"), "w", encoding="utf-8") as fh:
                fh.write("verify-metadata\n")
                fh.write("true\n")
            register = (
                "# Compatibility register\n\n"
                "| Item | Current value | Source | Owner role | Review trigger | Status |\n"
                "| --- | --- | --- | --- | --- | --- |\n"
                "| Strict dependency verification | verify-metadata=true | docs/x.md:1-2 "
                "| repository maintainer | dependency graph change | measured |\n"
            )
            reg_path = os.path.join(tmp, "REGISTER.md")
            with open(reg_path, "w", encoding="utf-8") as fh:
                fh.write(register)
            rows, findings = chk.check(reg_path, tmp)
            fired = self.assert_fired(findings, "A7", "Strict dependency verification",
                                      ignore=("A6",))
            print("  RED 19 fired: %s" % fired[2])
        finally:
            shutil.rmtree(tmp)

    def test_components_are_computed(self):
        # The computation itself, asserted directly: deleting components from
        # compute_value leaves test_red_15 unable to fire, and this test names why.
        lines = chk.read_lines(TREE, "gradle/verification-metadata.xml")
        self.assertIsNotNone(lines, "verification-metadata.xml must be readable")
        computed = chk.compute_value("gradle/verification-metadata.xml", lines)
        self.assertIn("components", computed,
                      "compute_value no longer counts <component> entries")
        self.assertEqual(computed["components"], 360)

    def test_citation_continuation_is_checked_not_dropped(self):
        # A citation form the reader silently ignores proves nothing: `path:3, :32-38`
        # must resolve to two ranges, and a bare path to a whole-file citation.
        parse = chk.parse_citations
        self.assertEqual(parse("docs/x.md:3, :32-38"),
                         [("docs/x.md", 3, None), ("docs/x.md", 32, 38)])
        self.assertEqual(parse("gradle/verification-metadata.xml"),
                         [("gradle/verification-metadata.xml", None, None)])


if __name__ == "__main__":
    unittest.main(verbosity=2)