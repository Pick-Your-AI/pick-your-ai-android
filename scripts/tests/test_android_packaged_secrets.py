"""Seeded-secret and build-metadata inspection of the packaged preview APK (part of #89).

Runs in CI through the existing `test_android*.py` discovery step with synthetic APKs,
so every leak channel the real inspection relies on is proven to fail before the
preview job runs `scripts/check_packaged_secrets.py inspect` on the built APK.
"""

import contextlib
import copy
import importlib.util
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import zipfile

import yaml

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("packaged_secrets", ROOT / "scripts/check_packaged_secrets.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

CLEAN_ENTRIES = {
    "AndroidManifest.xml": b"\x03\x00\x08\x00synthetic manifest",
    "classes.dex": b"dex\n035\x00" + b"ai/pickyour/android/preview/PreviewActivity" * 20,
    "resources.arsc": "Pick Your AI preview".encode("utf-16-le"),
    "assets/catalog.json": b'{"schema":"pyai.v1","items":[]}',
    "META-INF/com/android/build/gradle/app-metadata.properties": b"appMetadataVersion=1.1\n",
}


def write_apk(path, entries, comment=b""):
    with zipfile.ZipFile(path, "w") as archive:
        for name, data in entries.items():
            method = zipfile.ZIP_STORED if name.endswith(".arsc") else zipfile.ZIP_DEFLATED
            archive.writestr(zipfile.ZipInfo(name), data, compress_type=method)
        archive.comment = comment
    return path


def nested_jar(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buffer.getvalue()


class SeededRun(unittest.TestCase):
    """Seeds into a temporary Gradle home and GITHUB_ENV, as the preview job does."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.base = Path(self.directory.name)
        self.gradle_home = self.base / "gradle-home"
        self.github_env = self.base / "github-env"
        self.masks = check.seed(self.github_env, self.gradle_home)
        self.environment = dict(line.split("=", 1) for line in self.github_env.read_text().splitlines())
        self.seeded = check.seeded_values(self.environment, self.gradle_home)
        self.canaries = [self.environment[item.variable] for item in check.SEEDS]

    def apk(self, entries=None, comment=b""):
        return write_apk(self.base / "preview.apk", CLEAN_ENTRIES if entries is None else entries, comment)

    def kinds(self, path, metadata=None):
        findings, _ = check.inspect(path, self.seeded, metadata or {})
        return {kind for _, kind in findings}


class SeedTest(SeededRun):
    def test_seed_writes_three_distinct_masked_canaries(self):
        self.assertEqual(sorted(self.environment), sorted(item.variable for item in check.SEEDS))
        self.assertEqual(len(set(self.canaries)), 3)
        self.assertEqual(sorted(self.masks), sorted(f"::add-mask::{value}" for value in self.canaries))
        properties = (self.gradle_home / "gradle.properties").read_text()
        self.assertIn(f"pyaiSeededSigningPassword={self.environment['PYAI_SEEDED_SIGNING_PASSWORD']}\n", properties)

    def test_seed_keeps_existing_gradle_properties_and_refuses_a_second_seed(self):
        home = self.base / "existing-home"
        home.mkdir()
        (home / "gradle.properties").write_text("org.gradle.caching=true")
        check.seed(self.base / "env-2", home)
        lines = (home / "gradle.properties").read_text().splitlines()
        self.assertEqual(lines[0], "org.gradle.caching=true")
        self.assertTrue(lines[1].startswith("pyaiSeededSigningPassword=pyaisigningpassword-"))
        with self.assertRaisesRegex(check.InspectionFailure, "SEED_ALREADY_PRESENT"):
            check.seed(self.base / "env-3", home)

    def test_each_run_makes_new_canaries(self):
        again = check.seed(self.base / "env-again", self.base / "home-again")
        self.assertTrue(set(again).isdisjoint(self.masks))

    def test_gradle_user_home_follows_the_environment(self):
        self.assertEqual(check.gradle_user_home({"GRADLE_USER_HOME": "/g", "HOME": "/h"}), Path("/g"))
        self.assertEqual(check.gradle_user_home({"HOME": "/h"}), Path("/h/.gradle"))
        with self.assertRaisesRegex(check.InspectionFailure, "GRADLE_USER_HOME_UNKNOWN"):
            check.gradle_user_home({})


class FailClosedTest(SeededRun):
    def test_missing_or_malformed_seed_fails(self):
        for item in check.SEEDS:
            for value in (None, "", "pyaiapikey-short", self.environment[item.variable].upper(),
                          "other-" + "0" * 32):
                environment = dict(self.environment)
                if value is None:
                    environment.pop(item.variable)
                else:
                    environment[item.variable] = value
                with self.subTest(variable=item.variable, value=value):
                    with self.assertRaisesRegex(check.InspectionFailure, "SEED_MISSING_OR_MALFORMED"):
                        check.seeded_values(environment, self.gradle_home)

    def test_seed_removed_from_gradle_home_fails(self):
        (self.gradle_home / "gradle.properties").write_text("org.gradle.caching=true\n")
        with self.assertRaisesRegex(check.InspectionFailure, "SEED_GRADLE_HOME_MISSING"):
            check.seeded_values(self.environment, self.gradle_home)
        (self.gradle_home / "gradle.properties").unlink()
        with self.assertRaisesRegex(check.InspectionFailure, "SEED_GRADLE_HOME_MISSING"):
            check.seeded_values(self.environment, self.gradle_home)

    def test_unreadable_missing_or_empty_apk_fails(self):
        broken = self.base / "broken.apk"
        broken.write_bytes(b"not an archive")
        with self.assertRaisesRegex(check.InspectionFailure, "ARCHIVE_UNREADABLE"):
            check.inspect(broken, self.seeded, {})
        with self.assertRaisesRegex(check.InspectionFailure, "APK_NOT_REGULAR"):
            check.inspect(self.base / "missing.apk", self.seeded, {})
        with self.assertRaisesRegex(check.InspectionFailure, "APK_EMPTY"):
            check.inspect(self.apk({}), self.seeded, {})


class InspectionTest(SeededRun):
    def test_clean_apk_passes(self):
        findings, count = check.inspect(self.apk(), self.seeded, {"/home/runner": "runner-home-path"})
        self.assertEqual(findings, [])
        self.assertEqual(count, len(CLEAN_ENTRIES))

    def test_each_seed_is_found_in_a_compressed_dex(self):
        for item, canary in zip(check.SEEDS, self.canaries):
            entries = dict(CLEAN_ENTRIES)
            entries["classes2.dex"] = b"dex\n035\x00BuildConfig\x00" + canary.encode() + b"\x00"
            with self.subTest(seed=item.kind):
                self.assertEqual(self.kinds(self.apk(entries)), {item.kind})

    def test_random_part_alone_upper_case_and_utf16_are_found(self):
        random = self.canaries[0].split("-", 1)[1]
        cases = {
            "random part only": random.encode(),
            "upper case": self.canaries[0].upper().encode(),
            "UTF-16LE string pool": random.encode("utf-16-le"),
            "UTF-16BE": random.encode("utf-16-be"),
        }
        for name, payload in cases.items():
            entries = dict(CLEAN_ENTRIES)
            entries["resources.arsc"] = b"\x02\x00\x0c\x00" + payload
            with self.subTest(case=name):
                self.assertEqual(self.kinds(self.apk(entries)), {"seeded-environment-variable"})

    def test_seed_in_a_nested_archive_entry_name_or_apk_comment_is_found(self):
        canary = self.canaries[1]
        nested = dict(CLEAN_ENTRIES)
        nested["assets/vendor.jar"] = nested_jar({"config.properties": f"apiKey={canary}\n".encode()})
        named = dict(CLEAN_ENTRIES)
        named[f"assets/{canary}.json"] = b"{}"
        for name, path in (("nested jar", self.apk(nested)), ("entry name", self.apk(named)),
                           ("archive comment", self.apk(comment=canary.encode()))):
            with self.subTest(channel=name):
                self.assertEqual(self.kinds(path), {"seeded-gradle-project-property"})

    def test_an_entry_name_that_leaks_is_reported_by_index_only(self):
        for directory in (False, True):
            entries = dict(CLEAN_ENTRIES)
            name = f"assets/{self.canaries[1]}" + ("/" if directory else ".json")
            entries[name] = b"" if directory else b"{}"
            findings, _ = check.inspect(self.apk(entries), self.seeded, {})
            with self.subTest(directory=directory):
                self.assertEqual({kind for _, kind in findings}, {"seeded-gradle-project-property"})
                for where, _ in findings:
                    self.assertTrue(where == "raw APK bytes" or where.startswith("entry #"), where)
                    self.assertNotIn(self.canaries[1].split("-", 1)[1], where)

    def test_findings_name_the_entry_but_not_unusual_names(self):
        entries = dict(CLEAN_ENTRIES)
        entries["assets/ok.txt"] = self.canaries[2].encode()
        entries["assets/odd name?.txt"] = self.canaries[2].encode()
        findings, _ = check.inspect(self.apk(entries), self.seeded, {})
        places = {where for where, _ in findings}
        self.assertIn("assets/ok.txt", places)
        self.assertTrue(any(place.startswith("entry #") for place in places))
        self.assertFalse(any("odd" in place for place in places))

    def test_build_machine_paths_and_host_name_are_found(self):
        metadata, skipped = check.metadata_values(
            {"HOME": "/home/runner", "GITHUB_WORKSPACE": "/home/runner/work/app/app/",
             "RUNNER_TEMP": "/home/runner/work/_temp"}, "fv-az1234-56")
        self.assertEqual(skipped, [])
        self.assertEqual(metadata["/home/runner/work/app/app"], "runner-workspace-path")
        for payload, kind in ((b"/home/runner/work/app/app/preview/src/main/x.kt", "runner-workspace-path"),
                              ("FV-AZ1234-56".encode("utf-16-le"), "runner-host-name"),
                              (b"/home/runner/work/_temp/x", "runner-temporary-path")):
            entries = dict(CLEAN_ENTRIES)
            entries["classes.dex"] = CLEAN_ENTRIES["classes.dex"] + payload
            with self.subTest(kind=kind):
                self.assertIn(kind, self.kinds(self.apk(entries), metadata))

    def test_generic_or_short_metadata_is_skipped_not_searched(self):
        metadata, skipped = check.metadata_values({"HOME": "/", "RUNNER_TEMP": "tmp"}, "localhost")
        self.assertEqual(metadata, {})
        self.assertEqual(sorted(skipped), ["runner-home-path", "runner-host-name",
                                           "runner-temporary-path", "runner-workspace-path"])
        self.assertEqual(check.metadata_values({}, "box")[0], {})


class CommandLineTest(SeededRun):
    def run_main(self, apk):
        environment = dict(self.environment, GRADLE_USER_HOME=str(self.gradle_home),
                           HOME="/home/runner", GITHUB_WORKSPACE="/home/runner/work/app/app")
        out, err = io.StringIO(), io.StringIO()
        with mock.patch.dict(os.environ, environment, clear=True), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = check.main(["inspect", "--apk", str(apk)])
        return code, out.getvalue(), err.getvalue()

    def test_clean_apk_passes_from_the_command_line(self):
        code, out, err = self.run_main(self.apk())
        self.assertEqual(code, 0, err)
        self.assertIn("none found", out)

    def test_a_leak_fails_without_printing_any_value(self):
        entries = dict(CLEAN_ENTRIES)
        entries["classes.dex"] += self.canaries[0].encode() + b"/home/runner/work/app/app"
        code, out, err = self.run_main(self.apk(entries))
        self.assertEqual(code, 1)
        self.assertIn("classes.dex: seeded-environment-variable", err)
        self.assertIn("classes.dex: runner-workspace-path", err)
        for value in self.canaries + [canary.split("-", 1)[1] for canary in self.canaries]:
            self.assertNotIn(value, out + err)
        self.assertNotIn("/home/runner", out + err)

    def test_a_leak_in_an_entry_name_or_nested_name_is_not_printed(self):
        entries = dict(CLEAN_ENTRIES)
        entries[f"assets/{self.canaries[2]}.json"] = b"{}"
        entries["assets/home/runner/work/app/app.jar"] = nested_jar({f"{self.canaries[0]}.txt": b"x"})
        code, out, err = self.run_main(self.apk(entries))
        self.assertEqual(code, 1)
        self.assertIn("(name): seeded-gradle-user-home-property", err)
        self.assertIn("(name): seeded-environment-variable", err)
        self.assertIn("(name): runner-workspace-path", err)
        for value in self.canaries + [canary.split("-", 1)[1] for canary in self.canaries]:
            self.assertNotIn(value, out + err)
        self.assertNotIn("/home/runner", out + err)

    def test_seed_command_prints_only_masks_and_a_summary(self):
        github_env = self.base / "cli-env"
        out = io.StringIO()
        with mock.patch.dict(os.environ, {"GRADLE_USER_HOME": str(self.base / "cli-home")}, clear=True), \
                contextlib.redirect_stdout(out):
            self.assertEqual(check.main(["seed", "--github-env", str(github_env)]), 0)
        lines = out.getvalue().splitlines()
        self.assertEqual(sum(line.startswith("::add-mask::") for line in lines), 3)
        self.assertEqual(lines[-1], "Seeded 3 fresh canary credentials for the packaged preview build.")

    def test_an_apk_older_than_the_seed_fails(self):
        apk = self.apk()
        properties = self.gradle_home / "gradle.properties"
        before = properties.stat().st_mtime_ns - 60_000_000_000
        os.utime(apk, ns=(before, before))
        code, out, err = self.run_main(apk)
        self.assertEqual(code, 1)
        self.assertIn("APK_PREDATES_SEED", err)
        self.assertNotIn("none found", out)


SEED_RUN = 'python scripts/check_packaged_secrets.py seed --github-env "$GITHUB_ENV"'
INSPECT_RUN = f"python scripts/check_packaged_secrets.py inspect --apk {check.APK_PATH}"
WORKFLOW = yaml.safe_load((ROOT / ".github/workflows/core.yml").read_text(encoding="utf-8"))


def wiring_problems(workflow):
    """Return why the preview job's seed and inspection wiring can't be trusted, if it can't."""
    steps = workflow["jobs"]["android-preview"]["steps"]
    runs = [str(step.get("run", "")) for step in steps]
    lines = [[line.strip() for line in run.splitlines()] for run in runs]
    seeds = [i for i, run in enumerate(runs) if "check_packaged_secrets.py seed" in run]
    inspects = [i for i, run in enumerate(runs) if "check_packaged_secrets.py inspect" in run]
    handoffs = [i for i, step in enumerate(steps) if step.get("id") == "apk-handoff"]
    problems = []
    for code, found in (("SEED_STEP_COUNT", seeds), ("INSPECT_STEP_COUNT", inspects),
                        ("HANDOFF_STEP_COUNT", handoffs)):
        if len(found) != 1:
            problems.append(code)
    if problems:
        return problems
    seed, inspect, handoff = seeds[0], inspects[0], handoffs[0]
    gradle = [i for i, run in enumerate(runs) if "gradlew" in run]
    if SEED_RUN not in lines[seed]:
        problems.append("SEED_COMMAND")
    if INSPECT_RUN not in lines[inspect]:
        problems.append("INSPECT_COMMAND")
    if check.APK_PATH not in runs[handoff]:
        problems.append("HANDOFF_APK_PATH")
    if any(i <= seed for i in gradle):
        problems.append("GRADLE_BEFORE_SEED")
    if not any(seed < i < inspect and ":preview:assembleDebug" in runs[i] for i in gradle):
        problems.append("NO_BUILD_BETWEEN_SEED_AND_INSPECT")
    if any(i > inspect for i in gradle):
        problems.append("GRADLE_AFTER_INSPECT")
    if inspect > handoff:
        problems.append("INSPECT_AFTER_HANDOFF")
    for i in (seed, inspect):
        if "if" in steps[i] or steps[i].get("continue-on-error"):
            problems.append("STEP_MAY_BE_SKIPPED")
    return problems


class WorkflowWiringTest(unittest.TestCase):
    """Pins the core.yml wiring that the real inspection depends on."""

    def mutated(self):
        workflow = copy.deepcopy(WORKFLOW)
        steps = workflow["jobs"]["android-preview"]["steps"]
        find = lambda text: next(i for i, step in enumerate(steps) if text in str(step.get("run", "")))
        return workflow, steps, find

    def test_current_workflow_seeds_before_the_build_and_inspects_the_handed_off_apk(self):
        self.assertEqual(wiring_problems(WORKFLOW), [])

    def test_seed_moved_after_the_build_fails(self):
        workflow, steps, find = self.mutated()
        seed = steps.pop(find("check_packaged_secrets.py seed"))
        steps.insert(find(":preview:assembleDebug") + 1, seed)
        self.assertIn("GRADLE_BEFORE_SEED", wiring_problems(workflow))

    def test_removed_seed_or_inspection_fails(self):
        for marker, code in (("check_packaged_secrets.py seed", "SEED_STEP_COUNT"),
                             ("check_packaged_secrets.py inspect", "INSPECT_STEP_COUNT")):
            workflow, steps, find = self.mutated()
            steps.pop(find(marker))
            with self.subTest(code=code):
                self.assertIn(code, wiring_problems(workflow))

    def test_inspection_of_another_apk_or_a_swallowed_failure_fails(self):
        for replacement in (INSPECT_RUN.replace(check.APK_PATH, "/tmp/old.apk"), INSPECT_RUN + " || true"):
            workflow, steps, find = self.mutated()
            step = steps[find("check_packaged_secrets.py inspect")]
            step["run"] = step["run"].replace(INSPECT_RUN, replacement)
            with self.subTest(replacement=replacement):
                self.assertIn("INSPECT_COMMAND", wiring_problems(workflow))

    def test_rebuild_after_the_inspection_fails(self):
        workflow, steps, find = self.mutated()
        steps.insert(find("check_packaged_secrets.py inspect") + 1,
                     {"name": "rebuild", "run": "./gradlew --no-daemon :preview:assembleDebug"})
        self.assertIn("GRADLE_AFTER_INSPECT", wiring_problems(workflow))

    def test_conditional_or_tolerated_steps_fail(self):
        for marker in ("check_packaged_secrets.py seed", "check_packaged_secrets.py inspect"):
            for key, value in (("if", "${{ false }}"), ("continue-on-error", True)):
                workflow, steps, find = self.mutated()
                steps[find(marker)][key] = value
                with self.subTest(marker=marker, key=key):
                    self.assertIn("STEP_MAY_BE_SKIPPED", wiring_problems(workflow))


if __name__ == "__main__":
    unittest.main()
