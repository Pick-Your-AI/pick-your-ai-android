"""Host-side guard tests; these do not install or run an Android app."""

import copy
import hashlib
import importlib.util
import io
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, call, patch
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("emulator_smoke", ROOT / "scripts/android_emulator_smoke.py")
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)


def node(text="", kind="android.widget.TextView", package=smoke.PACKAGE, box="[0,0][100,100]", *, scrollable=None):
    result = ET.Element("node", text=text, **{"class": kind, "package": package, "bounds": box, "enabled": "true"})
    if scrollable is not None:
        result.set("scrollable", scrollable)
    return result


def ready_checks():
    return {name: {"exit_code": 0, "stdout_tail": expected[-1], "stderr_tail": "", "output_truncated": False}
            for name, _, expected in smoke.GUEST_READINESS_COMMANDS}


def interactive_answers():
    home = '<hierarchy rotation="0"><node package="com.android.launcher3" bounds="[0,0][100,100]" /></hierarchy>'
    focus = ("  mCurrentFocus=Window{abc u0 com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher}\n"
             "  mFocusedWindow=Window{abc u0 com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher}\n")
    return [subprocess.CompletedProcess([], 0, "Test barrier passed\nFinished application barriers!\n", ""),
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.CompletedProcess([], 0, "UI hierchary dumped to: " + smoke.UI_DUMP_PATH + "\n", ""),
            subprocess.CompletedProcess([], 0, home, ""),
            subprocess.CompletedProcess([], 0, focus, "")]


def ready_interactive():
    device, readiness = Mock(spec=smoke.Device), {}
    device.adb.side_effect = interactive_answers()
    with patch.object(smoke.time, "monotonic", return_value=0):
        smoke.establish_interactive_readiness(device, readiness, 180)
    return readiness["interactive"]


class ReadinessClock:
    def __init__(self):
        self.now = 0

    def monotonic(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


class HomeSearchWidgetGuardTest(unittest.TestCase):
    QSB_PACKAGE = "com.android.quicksearchbox"

    @classmethod
    def answers(cls, system_ui=False):
        answers = interactive_answers()
        root = ET.fromstring(answers[3].stdout)
        root.find("node").append(node(package=cls.QSB_PACKAGE, box="[8,8][92,24]"))
        if system_ui:
            root.append(node(package="com.android.systemui"))
        answers[3].stdout = ET.tostring(root, encoding="unicode")
        return answers

    def test_embedded_search_widget_retains_complete_home_evidence_and_command_sequence(self):
        for system_ui in (False, True):
            for dump_status in (0, 137):
                device, readiness = Mock(spec=smoke.Device), {}
                answers = self.answers(system_ui)
                answers[2].returncode = dump_status
                device.adb.side_effect = answers
                with self.subTest(system_ui=system_ui, dump_status=dump_status), \
                        patch.object(smoke.time, "monotonic", return_value=0):
                    smoke.establish_interactive_readiness(device, readiness, 180)
                state = readiness["interactive"]
                self.assertTrue(smoke.interactive_readiness_passes(state))
                self.assertTrue(smoke.framework_barrier_passes(state["barrier"]))
                self.assertTrue(smoke.home_focus_passes(state["focus"]))
                expected_packages = [smoke.HOME_PACKAGE, self.QSB_PACKAGE]
                if system_ui:
                    expected_packages.append("com.android.systemui")
                self.assertEqual(expected_packages, state["home_hierarchy"]["packages"])
                self.assertEqual(1, state["home_hierarchy"]["visible_home_nodes"])
                self.assertEqual(hashlib.sha256(answers[3].stdout.encode()).hexdigest(),
                                 state["home_hierarchy"]["read_text_sha256"])
                self.assertEqual({"attempted": 1, "completed": 1, "exit_137": int(dump_status == 137)},
                                 state["ui_hierarchy_dumps"])
                self.assertEqual(5, device.adb.call_count)
                self.assertEqual([120, 30, 20, 30, 5],
                                 [item.kwargs["timeout"] for item in device.adb.call_args_list])
                self.assertNotIn("first_failed_attempt", state["ui_hierarchy_observations"])
                device.launch.assert_not_called()

    def test_exact_null_root_then_search_widget_retains_the_failed_home_attempt(self):
        clean = self.answers()
        answers = clean[:1] + [subprocess.CompletedProcess([], 0, "", ""),
                              subprocess.CompletedProcess([], 0, "", smoke.HOME_ROOT_UNAVAILABLE)] + clean[1:]
        device, readiness = Mock(spec=smoke.Device), {}
        device.adb.side_effect = answers
        with patch.object(smoke.time, "monotonic", return_value=0):
            smoke.establish_interactive_readiness(device, readiness, 180)
        state = readiness["interactive"]
        self.assertTrue(smoke.interactive_readiness_passes(state))
        self.assertEqual(7, device.adb.call_count)
        self.assertEqual(2, state["ui_hierarchy_observations"]["attempted"])
        first = state["ui_hierarchy_observations"]["first_failed_attempt"]
        self.assertTrue(smoke.home_root_unavailable_passes(first))
        self.assertEqual(smoke.HOME_ROOT_UNAVAILABLE, first["commands"]["dump"]["stderr"]["prefix"])
        device.launch.assert_not_called()

    def test_search_widget_cannot_supply_missing_home_or_admit_an_unexpected_package(self):
        clean = self.answers()[3].stdout
        invalid = [clean.replace(smoke.HOME_PACKAGE, self.QSB_PACKAGE),
                   clean.replace("[0,0][100,100]", "[0,0][0,0]"),
                   clean.replace('rotation="0"', 'rotation="1"')]
        for package in ("android", smoke.PACKAGE, "example.foreign.widget", self.QSB_PACKAGE + ".other"):
            root = ET.fromstring(clean)
            root.append(node(package=package))
            invalid.append(ET.tostring(root, encoding="unicode"))
        for raw in invalid:
            device, readiness = Mock(spec=smoke.Device), {}
            answers = self.answers()
            answers[3].stdout = raw
            device.adb.side_effect = answers
            with self.subTest(xml=raw), patch.object(smoke.time, "monotonic", return_value=0), \
                    self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertFalse(readiness["interactive"]["ready"])
            self.assertEqual(5, device.adb.call_count)
            device.launch.assert_not_called()

    def test_embedded_search_package_never_accepts_search_activity_or_anr_focus(self):
        for focused_window in (
                self.QSB_PACKAGE + "/" + self.QSB_PACKAGE + ".SearchActivity",
                "Application Not Responding: com.android.systemui"):
            device, readiness = Mock(spec=smoke.Device), {}
            answers = self.answers()
            answers[4].stdout = answers[4].stdout.replace(smoke.HOME_WINDOW, focused_window)
            device.adb.side_effect = answers
            with self.subTest(focused_window=focused_window), \
                    patch.object(smoke.time, "monotonic", return_value=0), self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 180)
            state = readiness["interactive"]
            self.assertFalse(state["ready"])
            self.assertFalse(smoke.home_focus_passes(state["focus"]))
            self.assertEqual(5, device.adb.call_count)
            device.launch.assert_not_called()

    def test_search_widget_receipt_rejects_noncanonical_or_foreign_package_lists(self):
        device, readiness = Mock(spec=smoke.Device), {}
        device.adb.side_effect = self.answers()
        with patch.object(smoke.time, "monotonic", return_value=0):
            smoke.establish_interactive_readiness(device, readiness, 180)
        valid = readiness["interactive"]
        self.assertTrue(smoke.interactive_readiness_passes(valid))
        for packages in (None, [], self.QSB_PACKAGE, [self.QSB_PACKAGE],
                         [self.QSB_PACKAGE, smoke.HOME_PACKAGE],
                         [smoke.HOME_PACKAGE, self.QSB_PACKAGE, self.QSB_PACKAGE],
                         [smoke.HOME_PACKAGE, self.QSB_PACKAGE, "example.foreign.widget"],
                         [smoke.HOME_PACKAGE, "com.android.systemui", self.QSB_PACKAGE],
                         (smoke.HOME_PACKAGE, self.QSB_PACKAGE)):
            changed = copy.deepcopy(valid)
            changed["home_hierarchy"]["packages"] = packages
            with self.subTest(packages=packages):
                self.assertFalse(smoke.interactive_readiness_passes(changed))

    def test_search_widget_cannot_override_read_stderr_or_the_existing_deadline(self):
        for failure in ("read_stderr", "deadline"):
            device, readiness, clock = Mock(spec=smoke.Device), {}, ReadinessClock()
            answers = self.answers()
            if failure == "read_stderr":
                answers[3].stderr = "read diagnostic"
            iterator = iter(enumerate(answers))

            def answer(*args, **kwargs):
                index, result = next(iterator)
                if failure == "deadline" and index == 4:
                    clock.now = 180
                return result

            device.adb.side_effect = answer
            with self.subTest(failure=failure), patch.object(smoke.time, "monotonic", clock.monotonic), \
                    self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertFalse(readiness["interactive"]["ready"])
            self.assertEqual(4 if failure == "read_stderr" else 5, device.adb.call_count)
            device.launch.assert_not_called()


class HomeRootRetryGuardTest(unittest.TestCase):
    NULL_ROOT = "ERROR: null root node returned by UiTestAutomationBridge.\n"

    @classmethod
    def answers(cls, failures=1):
        clean = interactive_answers()
        return (clean[:1] + [item for _ in range(failures) for item in (
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.CompletedProcess([], 0, "", cls.NULL_ROOT))] + clean[1:])

    def completed_state(self):
        device, readiness = Mock(spec=smoke.Device), {}
        device.adb.side_effect = self.answers()
        with patch.object(smoke.time, "monotonic", return_value=0):
            smoke.establish_interactive_readiness(device, readiness, 180)
        return readiness["interactive"]

    def test_home_null_root_can_precede_fresh_complete_xml_with_every_failure_retained(self):
        for failures in (1, 2):
            device, readiness = Mock(spec=smoke.Device), {}
            device.adb.side_effect = self.answers(failures)
            with self.subTest(failures=failures), patch.object(smoke.time, "monotonic", return_value=0):
                smoke.establish_interactive_readiness(device, readiness, 180)
            state = readiness["interactive"]
            self.assertTrue(smoke.interactive_readiness_passes(state))
            attempts = state["ui_hierarchy_observations"]["recent_attempts"]
            self.assertEqual(list(range(1, failures + 2)), [a["sequence"] for a in attempts])
            self.assertEqual(attempts[0], state["ui_hierarchy_observations"]["first_failed_attempt"])
            for attempt in attempts[:-1]:
                self.assertFalse(attempt["completed"])
                self.assertEqual("dump", attempt["stage"])
                self.assertEqual(self.NULL_ROOT, attempt["commands"]["dump"]["stderr"]["prefix"])
                self.assertEqual(hashlib.sha256(self.NULL_ROOT.encode()).hexdigest(),
                                 attempt["commands"]["dump"]["stderr"]["text_sha256"])
                self.assertNotIn("read", attempt["commands"])
            self.assertEqual({"attempted": failures + 1, "completed": 1, "exit_137": 0},
                             state["ui_hierarchy_dumps"])
            self.assertEqual(5 + 2 * failures, device.adb.call_count)
            self.assertEqual(1, sum(c.args == smoke.FRAMEWORK_BARRIER for c in device.adb.call_args_list))
            self.assertEqual(failures + 1, sum(c.args == ("shell", "rm", "-f", smoke.UI_DUMP_PATH)
                                              for c in device.adb.call_args_list))
            device.launch.assert_not_called()
            device.shell.assert_not_called()

    def test_home_persistent_null_root_stops_after_three_and_preserves_unrun_app_cases(self):
        device, receipt = Mock(spec=smoke.Device), {"cases": [{"id": name, "status": "not_run"}
                                                             for name in smoke.CASE_IDS]}
        checks = [subprocess.CompletedProcess([], 0, expected[-1], "")
                  for _, _, expected in smoke.GUEST_READINESS_COMMANDS]
        device.adb.side_effect = checks + self.answers(3)[:-4]
        with patch.object(smoke.time, "monotonic", return_value=0), self.assertRaises(smoke.SmokeFailure):
            smoke.wait_for_guest_ready(device, receipt)
        self.assertFalse(receipt["guest_readiness"]["ready"])
        state = receipt["guest_readiness"]["interactive"]
        self.assertFalse(smoke.interactive_readiness_passes(state))
        self.assertEqual(3, state["ui_hierarchy_observations"]["attempted"])
        self.assertEqual(3, len(state["ui_hierarchy_observations"]["recent_attempts"]))
        self.assertEqual({"attempted": 3, "completed": 0, "exit_137": 0}, state["ui_hierarchy_dumps"])
        self.assertEqual(16, device.adb.call_count)
        self.assertEqual({}, state["focus"])
        self.assertTrue(all(c["status"] == "not_run" for c in receipt["cases"]))
        device.launch.assert_not_called()

    def test_home_retry_keeps_original_absolute_deadline_and_each_existing_command_cap(self):
        device, readiness, clock = Mock(spec=smoke.Device), {}, ReadinessClock()
        answers = iter(zip(self.answers(), (120, 150, 170, 171, 172, 178, 179)))

        def answer(*args, **kwargs):
            result, clock.now = next(answers)
            return result

        device.adb.side_effect = answer
        with patch.object(smoke.time, "monotonic", clock.monotonic):
            smoke.establish_interactive_readiness(device, readiness, 180)
        self.assertEqual([120, 30, 20, 10, 9, 8, 2], [c.kwargs["timeout"] for c in device.adb.call_args_list])
        self.assertEqual(179, readiness["interactive"]["seconds"])
        self.assertTrue(smoke.interactive_readiness_passes(readiness["interactive"]))

    def test_home_null_root_arriving_at_deadline_never_starts_another_attempt(self):
        device, readiness, clock = Mock(spec=smoke.Device), {}, ReadinessClock()
        answers = iter(enumerate(self.answers()))

        def answer(*args, **kwargs):
            index, result = next(answers)
            if index == 2:
                clock.now = 1
            return result

        device.adb.side_effect = answer
        with patch.object(smoke.time, "monotonic", clock.monotonic), self.assertRaises(smoke.SmokeFailure):
            smoke.establish_interactive_readiness(device, readiness, 1)
        self.assertEqual(3, device.adb.call_count)
        state = readiness["interactive"]
        self.assertFalse(state["ready"])
        self.assertEqual(1, state["ui_hierarchy_observations"]["attempted"])
        self.assertEqual(self.NULL_ROOT, state["ui_hierarchy_observations"]["first_failed_attempt"]
                         ["commands"]["dump"]["stderr"]["prefix"])

    def test_home_only_exact_complete_null_root_response_is_retryable(self):
        variants = [(1, "", self.NULL_ROOT), (137, "", self.NULL_ROOT), (False, "", self.NULL_ROOT),
                    (0, "unexpected", self.NULL_ROOT), (0, "", self.NULL_ROOT.rstrip()),
                    (0, "", self.NULL_ROOT + "another diagnostic\n"), (0, "", ""),
                    (0, "", "ERROR: could not get idle state.\n")]
        for code, stdout, stderr in variants:
            device, readiness = Mock(spec=smoke.Device), {}
            answers = self.answers()
            answers[2] = subprocess.CompletedProcess([], code, stdout, stderr)
            device.adb.side_effect = answers
            with self.subTest(code=code, stdout=stdout, stderr=stderr), \
                    patch.object(smoke.time, "monotonic", return_value=0), self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertEqual(3, device.adb.call_count)
            self.assertFalse(readiness["interactive"]["ready"])
            self.assertEqual(1, readiness["interactive"]["ui_hierarchy_observations"]["attempted"])

    def test_home_retry_does_not_retry_or_replace_timeout_or_owned_process_failure(self):
        for original in (subprocess.TimeoutExpired(["adb"], 7, output=b"partial", stderr=b"error"),
                         smoke.SmokeFailure("Owned emulator process exited"), OSError("transport closed")):
            device, readiness = Mock(spec=smoke.Device), {}
            device.adb.side_effect = self.answers()[:4] + [original]
            with self.subTest(error=type(original).__name__), patch.object(smoke.time, "monotonic", return_value=0), \
                    self.assertRaises(type(original)) as raised:
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertIs(original, raised.exception)
            self.assertEqual(5, device.adb.call_count)
            state = readiness["interactive"]
            self.assertFalse(state["ready"])
            self.assertEqual(2, state["ui_hierarchy_observations"]["attempted"])
            self.assertEqual(self.NULL_ROOT, state["ui_hierarchy_observations"]["first_failed_attempt"]
                             ["commands"]["dump"]["stderr"]["prefix"])

    def test_home_retry_cannot_rescue_invalid_xml_read_diagnostic_or_anr_focus(self):
        for kind in ("xml", "read_stderr", "missing_home", "anr"):
            device, readiness = Mock(spec=smoke.Device), {}
            answers = self.answers()
            if kind == "xml":
                answers[5].stdout = "not XML"
            elif kind == "read_stderr":
                answers[5].stderr = "read diagnostic"
            elif kind == "missing_home":
                answers[5].stdout = answers[5].stdout.replace("com.android.launcher3", "android")
            else:
                answers[6].stdout = answers[6].stdout.replace(smoke.HOME_WINDOW,
                                                            "Application Not Responding: com.android.systemui")
            device.adb.side_effect = answers
            expected = ET.ParseError if kind == "xml" else smoke.SmokeFailure
            with self.subTest(kind=kind), patch.object(smoke.time, "monotonic", return_value=0), \
                    self.assertRaises(expected):
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertEqual(6 if kind in ("xml", "read_stderr") else 7, device.adb.call_count)
            self.assertFalse(readiness["interactive"]["ready"])
            self.assertEqual(2, readiness["interactive"]["ui_hierarchy_observations"]["attempted"])
            device.launch.assert_not_called()

    def test_home_retry_receipt_requires_every_exact_failed_attempt_and_consistent_counts(self):
        valid = self.completed_state()
        self.assertTrue(smoke.interactive_readiness_passes(valid))
        mutations = [
            (("ui_hierarchy_observations", "attempted"), True),
            (("ui_hierarchy_observations", "attempted"), 4),
            (("ui_hierarchy_observations", "first_failed_attempt"), None),
            (("ui_hierarchy_observations", "recent_attempts"), []),
            (("ui_hierarchy_observations", "last_attempt"), {}),
            (("ui_hierarchy_dumps", "attempted"), 1),
            (("ui_hierarchy_dumps", "completed"), True),
            (("ui_hierarchy_dumps", "exit_137"), 1),
            (("ui_hierarchy_observations", "first_failed_attempt", "sequence"), 2),
            (("ui_hierarchy_observations", "first_failed_attempt", "stage"), "parse"),
            (("ui_hierarchy_observations", "first_failed_attempt", "commands", "dump", "exit_code"), 137),
            (("ui_hierarchy_observations", "first_failed_attempt", "commands", "dump", "command_timeout_seconds"), 20),
            (("ui_hierarchy_observations", "first_failed_attempt", "commands", "dump", "stderr", "text_sha256"), "0" * 64),
            (("ui_hierarchy_observations", "first_failed_attempt", "commands", "remove", "stderr"),
             smoke.ui_stream_observation("remove diagnostic")),
        ]
        for path, value in mutations:
            changed = copy.deepcopy(valid)
            target = changed
            for key in path[:-1]:
                target = target[key]
            target[path[-1]] = value
            with self.subTest(path=path, value=value):
                self.assertFalse(smoke.interactive_readiness_passes(changed))

    def test_installed_snapshot_still_fails_exact_null_root_without_retry(self):
        device, receipt = Mock(spec=smoke.Device), {}
        device.adb.side_effect = self.answers()[1:3]
        with patch.object(smoke.time, "monotonic", return_value=0), self.assertRaises(smoke.SmokeFailure):
            smoke.Ui(device, Path("unused"), receipt).snapshot()
        self.assertEqual(2, device.adb.call_count)
        self.assertEqual(1, receipt["ui_hierarchy_observations"]["attempted"])
        self.assertEqual(self.NULL_ROOT, receipt["ui_hierarchy_observations"]["first_failed_attempt"]
                         ["commands"]["dump"]["stderr"]["prefix"])


class EmulatorSmokeGuardTest(unittest.TestCase):
    def test_boot_poll_retains_transport_failure_then_completed_property(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        device.adb.side_effect = [subprocess.CompletedProcess([], 1, "", "adb: device offline"),
                                  subprocess.CompletedProcess([], 0, "0\n", ""),
                                  subprocess.CompletedProcess([], 0, "1\n", "")]
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            smoke.wait_for_boot_completed(device, receipt, 20)
        state = receipt["boot_wait"]
        self.assertTrue(state["completed"])
        self.assertEqual(3, state["attempts"])
        self.assertEqual(2, state["seconds"])
        self.assertEqual("adb: device offline", state["first_probe"]["stderr_tail"])
        self.assertEqual("1\n", state["last_probe"]["stdout_tail"])
        self.assertTrue(state["last_probe"]["boot_property_passed"])
        self.assertEqual([1, 2, 3], [p["attempt"] for p in state["recent_probes"]])
        self.assertEqual([call("shell", "getprop", "sys.boot_completed", timeout=10, check=False)] * 3,
                         device.adb.call_args_list)
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_boot_poll_deadline_streams_and_recent_history_are_bounded(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        device.adb.return_value = subprocess.CompletedProcess([], 1, "x" * 3000, "y" * 3000 + "offline")
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            with self.assertRaisesRegex(smoke.SmokeFailure, "did not boot within 21.5 seconds"):
                smoke.wait_for_boot_completed(device, receipt, 21.5)
        state = receipt["boot_wait"]
        self.assertFalse(state["completed"])
        self.assertEqual(22, state["attempts"])
        self.assertEqual(21.5, state["seconds"])
        self.assertEqual(1, state["first_probe"]["attempt"])
        self.assertEqual(list(range(7, 23)), [p["attempt"] for p in state["recent_probes"]])
        self.assertEqual(22, state["last_probe"]["attempt"])
        for probe in state["recent_probes"] + [state["first_probe"]]:
            self.assertTrue(probe["output_truncated"])
            self.assertEqual(1200, len(probe["stdout_tail"]))
            self.assertEqual(1200, len(probe["stderr_tail"]))
            self.assertTrue(probe["stderr_tail"].endswith("offline"))
        self.assertEqual(0.5, device.adb.call_args_list[-1].kwargs["timeout"])
        self.assertTrue(all(x.kwargs["timeout"] <= 10 for x in device.adb.call_args_list))

    def test_boot_property_must_succeed_without_error_before_its_deadline(self):
        for code, stdout, stderr in ((1, "1\n", ""), (0, "0\n", ""),
                                     (0, "11\n", ""), (0, "1\n", "device error")):
            receipt, clock = {}, ReadinessClock()
            device = Mock(spec=smoke.Device)
            device.adb.return_value = subprocess.CompletedProcess([], code, stdout, stderr)
            with self.subTest(code=code, stdout=stdout, stderr=stderr), \
                    patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
                with self.assertRaises(smoke.SmokeFailure):
                    smoke.wait_for_boot_completed(device, receipt, 1)
            self.assertFalse(receipt["boot_wait"]["completed"])
            self.assertFalse(receipt["boot_wait"]["last_probe"]["boot_property_passed"])
        receipt, clock = {}, ReadinessClock()

        def late_result(*args, **kwargs):
            clock.now = 2
            return subprocess.CompletedProcess([], 0, "1\n", "")

        device.adb.side_effect = late_result
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            with self.assertRaises(smoke.SmokeFailure):
                smoke.wait_for_boot_completed(device, receipt, 1)
        self.assertTrue(receipt["boot_wait"]["last_probe"]["boot_property_passed"])
        self.assertFalse(receipt["boot_wait"]["completed"])

    def test_boot_timeout_and_owned_process_errors_keep_the_original_failure(self):
        errors = [subprocess.TimeoutExpired(["adb"], 2, output=b"x" * 3000 + b"1", stderr=b"y" * 3000),
                  smoke.SmokeFailure("Owned emulator process exited")]
        for error in errors:
            receipt, clock = {}, ReadinessClock()
            device = Mock(spec=smoke.Device)
            device.adb.side_effect = error
            with self.subTest(error=type(error).__name__), \
                    patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
                with self.assertRaises(type(error)) as raised:
                    smoke.wait_for_boot_completed(device, receipt, 2)
            self.assertIs(error, raised.exception)
            device.adb.assert_called_once_with("shell", "getprop", "sys.boot_completed", timeout=2, check=False)
            state = receipt["boot_wait"]
            self.assertFalse(state["completed"])
            self.assertEqual(1, state["attempts"])
            self.assertNotIn("boot_property_passed", state["last_probe"])
            self.assertIn("error", state)
            if isinstance(error, subprocess.TimeoutExpired):
                self.assertEqual(2, state["last_probe"]["command_timeout_seconds"])
                self.assertEqual(1200, len(state["last_probe"]["stdout_tail"]))
                self.assertEqual(1200, len(state["last_probe"]["stderr_tail"]))
            else:
                self.assertEqual(str(error), state["last_probe"]["error"])

    def test_failed_boot_observations_only_read_the_owned_transport_and_keep_failure(self):
        receipt = {"status": "failed", "error": "original boot failure", "boot_wait": {"completed": False}}
        device = Mock(spec=smoke.Device)
        device.adb.return_value = subprocess.CompletedProcess([], 0, "device\n", "")
        smoke.retain_boot_failure_state(device, receipt)
        self.assertEqual([
            call("get-state", timeout=5, check=False),
            call("emu", "avd", "name", timeout=5, check=False),
            call("shell", "getprop", "ro.kernel.qemu", timeout=5, check=False),
            call("shell", "getprop", "init.svc.bootanim", timeout=5, check=False),
        ], device.adb.call_args_list)
        self.assertEqual("failed", receipt["status"])
        self.assertEqual("original boot failure", receipt["error"])
        self.assertFalse(receipt["boot_wait"]["completed"])
        self.assertEqual(4, len(receipt["boot_failure_observations"]["checks"]))
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_failed_boot_diagnostic_timeouts_are_bounded_and_cannot_mask_failure(self):
        receipt, clock = {"status": "failed", "error": "original"}, ReadinessClock()
        device = Mock(spec=smoke.Device)

        def timeout(*args, **kwargs):
            clock.now += kwargs["timeout"]
            raise subprocess.TimeoutExpired(["adb"], kwargs["timeout"], output=b"x" * 3000, stderr=b"offline")

        device.adb.side_effect = timeout
        with patch.object(smoke.time, "monotonic", clock.monotonic):
            smoke.retain_boot_failure_state(device, receipt)
        self.assertEqual("original", receipt["error"])
        self.assertEqual("failed", receipt["status"])
        self.assertEqual(20, receipt["boot_failure_observations"]["seconds"])
        self.assertEqual(4, len(receipt["boot_failure_observations"]["checks"]))
        for observed in receipt["boot_failure_observations"]["checks"].values():
            self.assertEqual(5, observed["command_timeout_seconds"])
            self.assertEqual(1200, len(observed["stdout_tail"]))
            self.assertEqual("offline", observed["stderr_tail"])
        device.adb.side_effect = smoke.SmokeFailure("Owned emulator process exited")
        smoke.retain_boot_failure_state(device, receipt)
        self.assertTrue(all(x["error"] == "Owned emulator process exited"
                            for x in receipt["boot_failure_observations"]["checks"].values()))
        self.assertEqual("original", receipt["error"])

    def test_invalid_boot_deadlines_fail_before_any_device_command(self):
        device = Mock(spec=smoke.Device)
        for timeout in (0, -1, 901, float("inf"), float("nan")):
            with self.subTest(timeout=timeout), self.assertRaisesRegex(smoke.SmokeFailure, "Invalid boot deadline"):
                smoke.wait_for_boot_completed(device, {}, timeout)
        device.adb.assert_not_called()

    def test_hvf_workflow_artifact_id_download_reaches_the_harness_apk_path(self):
        # v4.3.0 src/download-artifact.ts treats only a name lookup as a single
        # artifact download. An ID list needs merge-multiple even with one ID.
        # Exercise that pinned dependency's extraction rule with the workflow
        # inputs, including the previously broken default as a negative case.
        workflow = (ROOT / ".github/workflows/core.yml").read_text()
        action = "actions/download-artifact@d3f86a106a0bac45b974a628896c90dbdf5c8093"
        matches = re.findall(r"(?m)^      - uses: " + re.escape(action) + r"[^\n]*\n((?:        [^\n]*\n)+)", workflow)
        self.assertEqual(1, len(matches))
        inputs = dict(line.strip().split(":", 1) for line in matches[0].splitlines() if line.startswith("          "))
        inputs = {key: value.strip() for key, value in inputs.items()}
        self.assertEqual("${{ needs.android-preview.outputs.unsigned_artifact_id }}", inputs["artifact-ids"])
        self.assertNotIn("name", inputs)
        self.assertNotIn("pattern", inputs)
        self.assertEqual("true", inputs.get("merge-multiple"))
        artifact_name = "android-preview-" + "a" * 40
        # Environment evidence makes the observed producer archive repository-relative.
        # The separate artifact-handoff tests exercise that current multi-path root.
        archive_entry = Path("preview/build/outputs/apk/debug/preview-debug-unsigned.apk")
        expected = Path("preview/build/outputs/apk/debug/preview-debug-unsigned.apk")

        def extracted_path(options):
            root = Path(options["path"])
            return (root if options.get("name") or options.get("merge-multiple") == "true"
                    else root / artifact_name) / archive_entry

        self.assertEqual(expected, extracted_path(inputs))
        without_merge = dict(inputs)
        without_merge.pop("merge-multiple")
        self.assertNotEqual(expected, extracted_path(without_merge))

    def test_hvf_accepts_only_observed_host_support_without_kvm_or_permission_changes(self):
        with patch.dict(os.environ, {"PYAI_EMULATOR_MODE": "hvf", "RUNNER_ENVIRONMENT": "github-hosted",
                                     "RUNNER_OS": "macOS", "RUNNER_ARCH": "X64", "GITHUB_ACTIONS": "true",
                                     "ANDROID_HOME": "/sdk"}, clear=True), \
                patch.multiple(smoke.platform, system=lambda: "Darwin", machine=lambda: "x86_64",
                               mac_ver=lambda: ("15.7.9", (), "")), \
                patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False), \
                patch.object(smoke, "command", return_value=subprocess.CompletedProcess([], 0, "1\n", "")) as command, \
                patch.object(smoke, "check_kvm_access") as kvm, \
                patch.object(smoke.os, "chmod") as chmod, patch.object(smoke.os, "chown") as chown, \
                patch("sys.stdout", new_callable=io.StringIO):
            settings = smoke.emulation_settings()
        command.assert_called_once_with(["/usr/sbin/sysctl", "-n", "kern.hv_support"], timeout=10, check=False)
        self.assertEqual("hvf", settings["mode"])
        self.assertEqual("on", settings["accel_argument"])
        self.assertEqual(600, settings["boot_timeout_seconds"])
        self.assertFalse(settings["unsupported_software_opt_in"])
        self.assertTrue(smoke.hvf_host_passes(settings["host"]))
        self.assertEqual("15.7.9", settings["host"]["macos_version"])
        kvm.assert_not_called()
        chmod.assert_not_called()
        chown.assert_not_called()

    def test_hvf_rejects_foreign_or_unobserved_host_before_any_command(self):
        env = {"PYAI_EMULATOR_MODE": "hvf", "RUNNER_ENVIRONMENT": "github-hosted",
               "RUNNER_OS": "macOS", "RUNNER_ARCH": "X64", "GITHUB_ACTIONS": "true", "ANDROID_HOME": "/sdk"}
        for changed, system, machine in (
            ({"GITHUB_ACTIONS": "false"}, "Darwin", "x86_64"),
            ({"RUNNER_ENVIRONMENT": "self-hosted"}, "Darwin", "x86_64"),
            ({"RUNNER_OS": "Linux"}, "Darwin", "x86_64"),
            ({"RUNNER_ARCH": "ARM64"}, "Darwin", "x86_64"),
            ({"RUNNER_ARCH": ""}, "Darwin", "x86_64"),
            ({}, "Linux", "x86_64"),
            ({}, "Darwin", "arm64"),
        ):
            with self.subTest(changed=changed, system=system, machine=machine), \
                    patch.dict(os.environ, dict(env, **changed), clear=True), \
                    patch.object(smoke.platform, "system", return_value=system), \
                    patch.object(smoke.platform, "machine", return_value=machine), \
                    patch.object(smoke, "command") as command, patch.object(smoke, "check_kvm_access") as kvm:
                with self.assertRaisesRegex(smoke.SmokeFailure, "explicit GitHub-hosted Intel"):
                    smoke.emulation_settings()
                command.assert_not_called()
                kvm.assert_not_called()

    def test_hvf_failed_or_ambiguous_support_never_falls_back(self):
        env = {"PYAI_EMULATOR_MODE": "hvf", "RUNNER_ENVIRONMENT": "github-hosted",
               "RUNNER_OS": "macOS", "RUNNER_ARCH": "X64", "GITHUB_ACTIONS": "true", "ANDROID_HOME": "/sdk"}
        invalid = [(0, "0\n", ""), (1, "1\n", ""), (0, "1\n", "failure"),
                   (0, "1\n", " "), (0, "1\nextra", ""), (False, "1\n", ""),
                   (0, " " * 2048 + "1\n", "")]
        for code, stdout, stderr in invalid:
            with self.subTest(code=code, stdout=stdout[-12:], stderr=stderr), \
                    patch.dict(os.environ, env, clear=True), \
                    patch.multiple(smoke.platform, system=lambda: "Darwin", machine=lambda: "x86_64"), \
                    patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False), \
                    patch.object(smoke, "command", return_value=subprocess.CompletedProcess([], code, stdout, stderr)), \
                    patch.object(smoke, "check_kvm_access") as kvm:
                with self.assertRaisesRegex(smoke.SmokeFailure, "support is unavailable"):
                    smoke.emulation_settings()
                kvm.assert_not_called()
        with patch.dict(os.environ, env, clear=True), \
                patch.multiple(smoke.platform, system=lambda: "Darwin", machine=lambda: "x86_64"), \
                patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False), \
                patch.object(smoke, "command", side_effect=subprocess.TimeoutExpired(["sysctl"], 10)), \
                patch.object(smoke, "check_kvm_access") as kvm:
            with self.assertRaises(subprocess.TimeoutExpired):
                smoke.emulation_settings()
            kvm.assert_not_called()

    def test_hvf_acceleration_requires_complete_successful_hypervisor_output(self):
        valid = {"exit_code": 0, "stdout": "accel:\n0\nHypervisor.Framework OS X Version 15.7\naccel\n",
                 "stderr": "", "output_truncated": False}
        with patch.object(smoke, "command", return_value=subprocess.CompletedProcess([], 0, valid["stdout"], "")) as command, \
                patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False):
            self.assertEqual(valid, smoke.check_hvf_acceleration(Path("/sdk/emulator/emulator")))
        command.assert_called_once_with(["/sdk/emulator/emulator", "-accel-check"], timeout=30, check=False)
        for change in ({"exit_code": 1}, {"exit_code": False}, {"stderr": "warning"},
                       {"stdout": "Hypervisor.Framework is unavailable"},
                       {"stdout": "accel:\n0\nKVM is installed and usable.\naccel\n"},
                       {"stdout": valid["stdout"] + "unexpected"},
                       {"stdout": " " * 3000 + valid["stdout"]},
                       *({"stdout": valid["stdout"].replace("15.7", malformed)}
                         for malformed in (".", "15..7", ".15", "15."))):
            observed = dict(valid, **change)
            with self.subTest(change=change), patch.object(smoke, "command", return_value=subprocess.CompletedProcess(
                    [], observed["exit_code"], observed["stdout"], observed["stderr"])), \
                    patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False):
                with self.assertRaisesRegex(smoke.SmokeFailure, "did not confirm usable"):
                    smoke.check_hvf_acceleration(Path("/sdk/emulator/emulator"))
        with patch.object(smoke, "command", side_effect=subprocess.TimeoutExpired(["emulator"], 30)), \
                patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False):
            with self.assertRaises(subprocess.TimeoutExpired):
                smoke.check_hvf_acceleration(Path("/sdk/emulator/emulator"))

    def test_apk_handoff_rejects_missing_malformed_or_different_build_digest(self):
        actual = "a" * 64
        smoke.require_apk_handoff(actual, actual)
        for expected in (None, "", "a" * 63, "b" * 64, actual + "\n", actual.upper(), False):
            with self.subTest(expected=expected), self.assertRaisesRegex(smoke.SmokeFailure, "exact SHA-256 handoff"):
                smoke.require_apk_handoff(actual, expected)

    def test_hvf_refuses_missing_directory_or_linked_emulator_before_any_command(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            regular = root / "regular-emulator"
            regular.write_text("unused test file")
            for kind in ("missing", "directory", "symlink"):
                sdk = root / kind
                emulator = sdk / "emulator/emulator"
                emulator.parent.mkdir(parents=True)
                if kind == "directory":
                    emulator.mkdir()
                elif kind == "symlink":
                    emulator.symlink_to(regular)
                environment = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                               "RUNNER_OS": "macOS", "RUNNER_ARCH": "X64", "ANDROID_HOME": str(sdk)}
                with self.subTest(kind=kind), patch.dict(os.environ, environment, clear=True), \
                        patch.multiple(smoke.platform, system=lambda: "Darwin", machine=lambda: "x86_64"), \
                        patch.object(smoke, "command") as command, patch("sys.stdout", new_callable=io.StringIO):
                    with self.assertRaisesRegex(smoke.SmokeFailure, "existing Intel macOS emulator"):
                        smoke.check_hvf_access()
                    with self.assertRaisesRegex(smoke.SmokeFailure, "existing Intel macOS emulator"):
                        smoke.check_hvf_acceleration(emulator)
                    command.assert_not_called()

    def test_hvf_host_failure_retains_bounded_partial_receipt_and_original_error(self):
        environment = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                       "RUNNER_OS": "macOS", "RUNNER_ARCH": "X64", "ANDROID_HOME": "/sdk",
                       "PYAI_EMULATOR_MODE": "hvf"}
        answers = (subprocess.CompletedProcess([], 1, "x" * 3000, "failure"),
                   subprocess.TimeoutExpired("sysctl", 10, output=b"x" * 3000, stderr=b"partial"),
                   OSError("observed sysctl failure"))
        for answer in answers:
            receipt = {"status": "failed", "cases": [{"status": "not_run"} for _ in smoke.CASE_IDS]}

            def observe(*args, **kwargs):
                self.assertEqual({}, receipt["emulation"]["host"]["support_check"])
                if isinstance(answer, BaseException):
                    raise answer
                return answer

            with self.subTest(answer=type(answer).__name__), patch.dict(os.environ, environment, clear=True), \
                    patch.multiple(smoke.platform, system=lambda: "Darwin", machine=lambda: "x86_64"), \
                    patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False), \
                    patch.object(smoke, "command", side_effect=observe) as command, \
                    patch.object(smoke, "check_kvm_access") as kvm, patch("sys.stdout", new_callable=io.StringIO) as log:
                with self.assertRaises(type(answer) if isinstance(answer, BaseException) else smoke.SmokeFailure) as raised:
                    smoke.emulation_settings(receipt)
            if isinstance(answer, BaseException):
                self.assertIs(answer, raised.exception)
            host = receipt["emulation"]["host"]
            check = host["support_check"]
            self.assertFalse(smoke.hvf_host_passes(host))
            self.assertNotIn("kern_hv_support", host)
            self.assertLessEqual(len(check.get("stdout", "")), 1024)
            self.assertLessEqual(len(check.get("stderr", "")), 1024)
            self.assertIn("HVF host preflight:", log.getvalue())
            self.assertEqual("failed", receipt["status"])
            self.assertTrue(all(case["status"] == "not_run" for case in receipt["cases"]))
            command.assert_called_once_with(["/usr/sbin/sysctl", "-n", "kern.hv_support"], timeout=10, check=False)
            kvm.assert_not_called()
            if isinstance(answer, subprocess.TimeoutExpired):
                self.assertEqual(10, check["command_timeout_seconds"])
                self.assertEqual("x" * 1024, check["stdout"])
                self.assertEqual("partial", check["stderr"])
                self.assertTrue(check["output_truncated"])

    def test_hvf_acceleration_failure_retains_bounded_partial_receipt_and_original_error(self):
        answers = (subprocess.CompletedProcess([], 1, "x" * 3000, "failure"),
                   subprocess.TimeoutExpired("emulator", 30, output=b"x" * 3000, stderr=b"partial"),
                   OSError("observed emulator query failure"))
        for answer in answers:
            observed = {}
            receipt = {"status": "failed", "host_acceleration": observed}

            def observe(*args, **kwargs):
                self.assertIs(observed, receipt["host_acceleration"])
                self.assertEqual({}, observed)
                if isinstance(answer, BaseException):
                    raise answer
                return answer

            with self.subTest(answer=type(answer).__name__), \
                    patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False), \
                    patch.object(smoke, "command", side_effect=observe) as command, \
                    patch("sys.stdout", new_callable=io.StringIO) as log:
                with self.assertRaises(type(answer) if isinstance(answer, BaseException) else smoke.SmokeFailure) as raised:
                    smoke.check_hvf_acceleration(Path("/sdk/emulator/emulator"), observed)
            if isinstance(answer, BaseException):
                self.assertIs(answer, raised.exception)
            self.assertFalse(smoke.hvf_acceleration_passes(observed))
            self.assertLessEqual(len(observed.get("stdout", "")), 2048)
            self.assertLessEqual(len(observed.get("stderr", "")), 2048)
            self.assertEqual("failed", receipt["status"])
            self.assertIn("HVF acceleration preflight:", log.getvalue())
            command.assert_called_once_with(["/sdk/emulator/emulator", "-accel-check"], timeout=30, check=False)
            if isinstance(answer, subprocess.TimeoutExpired):
                self.assertEqual(30, observed["command_timeout_seconds"])
                self.assertEqual("x" * 2048, observed["stdout"])
                self.assertEqual("partial", observed["stderr"])
                self.assertTrue(observed["output_truncated"])

    def test_emulation_environment_removes_inherited_software_opt_in_for_hardware(self):
        inherited = {"ANDROID_I_WANT_MY_TCG": "inherited", "ANDROID_AVD_HOME": "/owned/avd", "OTHER": "retained"}
        before = dict(inherited)
        for mode in ("kvm", "hvf", "software"):
            with self.subTest(mode=mode):
                selected = smoke.emulation_environment(inherited, mode)
                self.assertIsNot(selected, inherited)
                self.assertEqual("/owned/avd", selected["ANDROID_AVD_HOME"])
                self.assertEqual("retained", selected["OTHER"])
                if mode == "software":
                    self.assertEqual("yes", selected["ANDROID_I_WANT_MY_TCG"])
                else:
                    self.assertNotIn("ANDROID_I_WANT_MY_TCG", selected)
                self.assertEqual(before, inherited)
        with self.assertRaises(smoke.SmokeFailure):
            smoke.emulation_environment(inherited, "automatic")
        self.assertEqual(before, inherited)

    def test_receipts_require_consistent_mode_settings_without_an_expected_mode_argument(self):
        receipt = {"source_commit": "a" * 40, "scope": "owned-installed-aosp-emulator", "status": "passed",
                   "unsigned_apk_unchanged": True, "unsigned_apk_sha256": "b" * 64,
                   "expected_unsigned_apk_sha256": "b" * 64,
                   "emulator_version": "Android emulator version 37.1.11.0 (build_id 15917651) (CL:N/A)",
                   "host_acceleration": {"exit_code": 0, "stderr": "", "output_truncated": False,
                                         "stdout": "accel:\n0\nKVM (version 12) is installed and usable.\naccel\n"},
                   "guest_readiness": {"ready": True, "ui_dump_path": smoke.UI_DUMP_PATH,
                                       "last_checks": ready_checks(), "interactive": ready_interactive()},
                   "cases": complete_installed_cases()}
        for value in (None, {}, {"mode": "automatic"}):
            receipt["emulation"] = value
            with self.subTest(value=value), self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(receipt, "a" * 40)
        receipt.pop("emulation")
        with self.assertRaises(smoke.SmokeFailure):
            smoke.complete_receipt(receipt, "a" * 40)
        for mode, accel, budget, opt_in in (("kvm", "on", 300, False), ("software", "off", 900, True)):
            settings = {"mode": mode, "accel_argument": accel, "boot_timeout_seconds": budget,
                        "unsupported_software_opt_in": opt_in}
            receipt["emulation"] = settings
            smoke.complete_receipt(receipt, "a" * 40)
            for field in settings:
                changed = copy.deepcopy(receipt)
                changed["emulation"].pop(field)
                with self.subTest(mode=mode, missing=field), self.assertRaises(smoke.SmokeFailure):
                    smoke.complete_receipt(changed, "a" * 40)
            for field, value in (("accel_argument", "off" if accel == "on" else "on"),
                                 ("boot_timeout_seconds", 900 if budget == 300 else 300),
                                 ("boot_timeout_seconds", 600),
                                 ("unsupported_software_opt_in", not opt_in)):
                changed = copy.deepcopy(receipt)
                changed["emulation"][field] = value
                with self.subTest(mode=mode, field=field), self.assertRaises(smoke.SmokeFailure):
                    smoke.complete_receipt(changed, "a" * 40)

    def test_kvm_requires_complete_acceleration_and_the_same_hardware_version(self):
        observed = {"exit_code": 0, "stdout": "accel:\n0\nKVM (version 12) is installed and usable.\naccel\n",
                    "stderr": "", "output_truncated": False}
        for output in (observed["stdout"], "accel:\n0\nKVM (version 12) is installed and usable.\n"):
            self.assertTrue(smoke.kvm_acceleration_passes(dict(observed, stdout=output)))
        for key, value in (("exit_code", False), ("exit_code", 1), ("stderr", "warning"),
                           ("output_truncated", True), ("command_timeout_seconds", 30), ("error", "failed"),
                           ("stdout", "accel:\n0\nKVM (version 12) is installed and usable.\nextra\n"),
                           ("stdout", "accel:\n0\nHypervisor.Framework OS X Version 15.7\naccel\n"),
                           ("stdout", "KVM is available")):
            with self.subTest(key=key, value=value):
                self.assertFalse(smoke.kvm_acceleration_passes(dict(observed, **{key: value})))
        self.assertTrue(smoke.kvm_emulator_version_passes("Android emulator version 37.1.11.0 (build_id 15917651) (CL:N/A)"))
        for version in (None, "", "Android emulator version 37.2.11.0 (build_id 15917651) (CL:N/A)",
                        "Android emulator version 37.1.11.0 (build_id 15917650) (CL:N/A)"):
            self.assertFalse(smoke.kvm_emulator_version_passes(version))

    def test_kvm_acceleration_failure_retains_the_complete_original_observation(self):
        for result in (subprocess.CompletedProcess([], 1, "accel:\n1\nKVM inaccessible\naccel\n", ""),
                       subprocess.CompletedProcess([], 0, "accel:\n0\nKVM (version 12) is installed and usable.\n", "warning")):
            observed = {}
            with patch.object(Path, "is_file", return_value=True), patch.object(Path, "is_symlink", return_value=False), \
                    patch.object(smoke, "command", return_value=result) as command:
                with self.assertRaises(smoke.SmokeFailure):
                    smoke.check_kvm_acceleration(Path("/owned/emulator"), observed)
            self.assertEqual(result.returncode, observed["exit_code"])
            self.assertEqual(result.stdout, observed["stdout"])
            self.assertEqual(result.stderr, observed["stderr"])
            command.assert_called_once_with(["/owned/emulator", "-accel-check"], timeout=30, check=False)

    def test_kvm_receipt_cannot_replace_handoff_acceleration_or_installed_cases(self):
        receipt = {"source_commit": "a" * 40, "scope": "owned-installed-aosp-emulator", "status": "passed",
                   "unsigned_apk_unchanged": True, "unsigned_apk_sha256": "b" * 64,
                   "expected_unsigned_apk_sha256": "b" * 64,
                   "emulator_version": "Android emulator version 37.1.11.0 (build_id 15917651) (CL:N/A)",
                   "emulation": {"mode": "kvm", "accel_argument": "on", "boot_timeout_seconds": 300,
                                 "unsupported_software_opt_in": False},
                   "host_acceleration": {"exit_code": 0, "stderr": "", "output_truncated": False,
                                         "stdout": "accel:\n0\nKVM (version 12) is installed and usable.\naccel\n"},
                   "guest_readiness": {"ready": True, "ui_dump_path": smoke.UI_DUMP_PATH,
                                       "last_checks": ready_checks(), "interactive": ready_interactive()},
                   "cases": complete_installed_cases()}
        smoke.complete_receipt(receipt, "a" * 40, expected_mode="kvm")
        for missing in ("emulator_version", "host_acceleration", "expected_unsigned_apk_sha256", "guest_readiness", "cases"):
            with self.subTest(missing=missing):
                changed = copy.deepcopy(receipt)
                changed.pop(missing)
                with self.assertRaises(smoke.SmokeFailure):
                    smoke.complete_receipt(changed, "a" * 40, expected_mode="kvm")

    def test_hvf_receipt_cannot_replace_host_handoff_or_installed_evidence(self):
        receipt = {"source_commit": "a" * 40, "scope": "owned-installed-aosp-emulator", "status": "passed",
                   "unsigned_apk_unchanged": True, "unsigned_apk_sha256": "b" * 64,
                   "expected_unsigned_apk_sha256": "b" * 64,
                   "emulation": {"mode": "hvf", "accel_argument": "on", "boot_timeout_seconds": 600,
                                 "unsupported_software_opt_in": False,
                                 "host": dict(smoke.HVF_HOST_IDENTITY, kern_hv_support="1", support_check={
                                     "exit_code": 0, "stdout": "1\n", "stderr": "", "output_truncated": False})},
                   "host_acceleration": {"exit_code": 0, "stderr": "", "output_truncated": False,
                                         "stdout": "accel:\n0\nHypervisor.Framework OS X Version 15.7\naccel\n"},
                   "guest_readiness": {"ready": True, "ui_dump_path": smoke.UI_DUMP_PATH,
                                       "last_checks": ready_checks(), "interactive": ready_interactive()},
                   "cases": complete_installed_cases()}
        smoke.complete_receipt(receipt, "a" * 40, expected_mode="hvf")
        smoke.complete_receipt(receipt, "a" * 40)
        invalid = []
        for key in ("expected_unsigned_apk_sha256", "unsigned_apk_sha256", "host_acceleration", "emulation"):
            changed = copy.deepcopy(receipt)
            changed.pop(key)
            invalid.append(changed)
        for key, value in (("mode", "software"), ("accel_argument", "off"),
                           ("boot_timeout_seconds", 300), ("boot_timeout_seconds", 900),
                           ("unsupported_software_opt_in", True), ("host", {"kern_hv_support": "1"})):
            changed = copy.deepcopy(receipt)
            changed["emulation"][key] = value
            invalid.append(changed)
        for name in ("support", "acceleration"):
            for missing in ("exit_code", "stdout", "stderr", "output_truncated"):
                changed = copy.deepcopy(receipt)
                target = (changed["emulation"]["host"]["support_check"] if name == "support"
                          else changed["host_acceleration"])
                target.pop(missing)
                invalid.append(changed)
            for key, value in (("exit_code", False), ("output_truncated", True),
                               ("command_timeout_seconds", 30), ("error", "failed")):
                changed = copy.deepcopy(receipt)
                target = (changed["emulation"]["host"]["support_check"] if name == "support"
                          else changed["host_acceleration"])
                target[key] = value
                invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["guest_readiness"]["last_checks"]["ui_dump_writable"]["exit_code"] = 1
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["cases"][0]["status"] = "not_run"
        invalid.append(changed)
        for changed in invalid:
            with self.subTest(receipt=changed), self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(changed, "a" * 40, expected_mode="hvf")
            with self.subTest(default_mode_receipt=changed), self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(changed, "a" * 40)

    def test_guest_readiness_requires_all_nine_checks_then_framework_and_home_on_the_verified_target(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        device.adb.side_effect = [subprocess.CompletedProcess([], 0, expected[-1], "")
                                  for _, _, expected in smoke.GUEST_READINESS_COMMANDS] + interactive_answers()
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            smoke.wait_for_guest_ready(device, receipt)
        device.verify_identity.assert_called_once_with()
        self.assertEqual([call("shell", *args, timeout=10, check=False)
                          for _, args, _ in smoke.GUEST_READINESS_COMMANDS] + [
                              call(*smoke.FRAMEWORK_BARRIER, timeout=120, check=False),
                              call("shell", "rm", "-f", smoke.UI_DUMP_PATH, timeout=30, check=False),
                              call("shell", "uiautomator", "dump", smoke.UI_DUMP_PATH, timeout=20, check=False),
                              call("exec-out", "cat", smoke.UI_DUMP_PATH, timeout=30, check=False),
                              call(*smoke.HOME_FOCUS_QUERY, timeout=5, check=False),
                          ], device.adb.call_args_list)
        self.assertTrue(receipt["guest_readiness"]["ready"])
        self.assertEqual(1, receipt["guest_readiness"]["attempts"])
        self.assertEqual(smoke.UI_DUMP_PATH, receipt["guest_readiness"]["ui_dump_path"])
        self.assertEqual(ready_checks(), receipt["guest_readiness"]["last_checks"])
        self.assertNotIn("first_incomplete_checks", receipt["guest_readiness"])
        self.assertTrue(smoke.interactive_readiness_passes(receipt["guest_readiness"]["interactive"]))
        self.assertNotIn("ui_hierarchy_dumps", receipt)
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_ui_dump_storage_queries_observe_existing_shell_temp_directory(self):
        self.assertEqual("/data/local/tmp/pyai-smoke-window.xml", smoke.UI_DUMP_PATH)
        self.assertEqual([
            ("ui_dump_directory", ("test", "-d", "/data/local/tmp"), ("",)),
            ("ui_dump_readable", ("test", "-r", "/data/local/tmp"), ("",)),
            ("ui_dump_writable", ("test", "-w", "/data/local/tmp"), ("",)),
            ("ui_dump_searchable", ("test", "-x", "/data/local/tmp"), ("",)),
        ], [entry for entry in smoke.GUEST_READINESS_COMMANDS if entry[0].startswith("ui_dump_")])

    def test_boot_property_alone_cannot_accept_locked_user_storage_or_failed_services(self):
        for key, change in (
            ("boot_completed", {"stdout_tail": ""}),
            ("boot_animation", {"stdout_tail": "running"}),
            ("current_user", {"stdout_tail": "10"}),
            ("user_state", {"stdout_tail": "RUNNING_UNLOCKING"}),
            ("user_state", {"stdout_tail": "RUNNING_LOCKED"}),
            ("user_state", {"stdout_tail": "User is not started: 0"}),
            ("package_manager", {"stdout_tail": ""}),
            ("ui_dump_directory", {"exit_code": 1}),
            ("ui_dump_readable", {"exit_code": 1}),
            ("ui_dump_writable", {"exit_code": 1, "stderr_tail": "Permission denied"}),
            ("ui_dump_searchable", {"exit_code": 1}),
            ("user_state", {"stderr_tail": "service failure"}),
            ("user_state", {"exit_code": False}),
            ("user_state", {"output_truncated": True}),
        ):
            with self.subTest(key=key, change=change):
                checks = ready_checks()
                checks[key].update(change)
                self.assertFalse(smoke.guest_readiness_checks_pass(checks))
        self.assertFalse(smoke.guest_readiness_checks_pass(None))
        checks = ready_checks()
        checks.pop("ui_dump_writable")
        self.assertFalse(smoke.guest_readiness_checks_pass(checks))

    def test_guest_readiness_rechecks_user_state_before_its_single_framework_sequence_without_launching(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        first = [subprocess.CompletedProcess([], 0, expected[-1], "")
                 for _, _, expected in smoke.GUEST_READINESS_COMMANDS]
        state_index = next(index for index, (name, _, _) in enumerate(smoke.GUEST_READINESS_COMMANDS)
                           if name == "user_state")
        first[state_index] = subprocess.CompletedProcess([], 0, "RUNNING_LOCKED", "")
        second = [subprocess.CompletedProcess([], 0, expected[-1], "")
                  for _, _, expected in smoke.GUEST_READINESS_COMMANDS]
        device.adb.side_effect = first + second + interactive_answers()
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            smoke.wait_for_guest_ready(device, receipt)
        state = receipt["guest_readiness"]
        self.assertTrue(state["ready"])
        self.assertEqual(2, state["attempts"])
        self.assertEqual("RUNNING_LOCKED", state["first_incomplete_checks"]["user_state"]["stdout_tail"])
        self.assertEqual("RUNNING_UNLOCKED", state["last_checks"]["user_state"]["stdout_tail"])
        self.assertEqual(1, state["seconds"])
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_guest_readiness_timeout_is_bounded_and_retains_actual_failed_probe(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        device.adb.return_value = subprocess.CompletedProcess([], 1, "", "Permission denied")
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            with self.assertRaisesRegex(smoke.SmokeFailure, "not established within 2 seconds"):
                smoke.wait_for_guest_ready(device, receipt, 2)
        state = receipt["guest_readiness"]
        self.assertFalse(state["ready"])
        self.assertEqual(2, state["attempts"])
        self.assertEqual(2, state["seconds"])
        self.assertEqual("Permission denied", state["last_checks"]["ui_dump_writable"]["stderr_tail"])
        self.assertTrue(all(call.kwargs["timeout"] <= 2 for call in device.adb.call_args_list))
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_timed_out_readiness_probe_cannot_pass_from_partial_stdout(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        device.adb.side_effect = subprocess.TimeoutExpired(["adb"], 1, output=b"RUNNING_UNLOCKED", stderr=b"partial")
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            with self.assertRaises(smoke.SmokeFailure):
                smoke.wait_for_guest_ready(device, receipt, 1)
        state = receipt["guest_readiness"]
        self.assertFalse(state["ready"])
        self.assertEqual(1, state["last_checks"]["user_state"]["command_timeout_seconds"])
        self.assertEqual("RUNNING_UNLOCKED", state["last_checks"]["user_state"]["stdout_tail"])

    def test_readiness_rejects_unverified_target_and_never_uses_truncated_output(self):
        device = Mock(spec=smoke.Device)
        device.verify_identity.side_effect = smoke.SmokeFailure("Different owned target")
        receipt = {}
        with self.assertRaisesRegex(smoke.SmokeFailure, "Different owned target"):
            smoke.wait_for_guest_ready(device, receipt)
        self.assertFalse(receipt["guest_readiness"]["ready"])
        device.adb.assert_not_called()
        device.verify_identity.side_effect = None
        device.adb.return_value = subprocess.CompletedProcess([], 0, "x" * 3000 + "RUNNING_UNLOCKED", "")
        clock = ReadinessClock()
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            with self.assertRaises(smoke.SmokeFailure):
                smoke.wait_for_guest_ready(device, receipt, 1)
        observed = receipt["guest_readiness"]["last_checks"]["user_state"]
        self.assertTrue(observed["output_truncated"])
        self.assertEqual(1200, len(observed["stdout_tail"]))

    def test_guest_readiness_cannot_acknowledge_a_complete_snapshot_after_its_deadline(self):
        receipt, clock = {}, ReadinessClock()
        device = Mock(spec=smoke.Device)
        answers = iter(smoke.GUEST_READINESS_COMMANDS)

        def answer(*args, **kwargs):
            name, _, expected = next(answers)
            if name == smoke.GUEST_READINESS_COMMANDS[-1][0]:
                clock.now = 2
            return subprocess.CompletedProcess([], 0, expected[-1], "")

        device.adb.side_effect = answer
        with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
            with self.assertRaises(smoke.SmokeFailure):
                smoke.wait_for_guest_ready(device, receipt, 1)
        self.assertTrue(smoke.guest_readiness_checks_pass(receipt["guest_readiness"]["last_checks"]))
        self.assertFalse(receipt["guest_readiness"]["ready"])

    def test_interactive_barrier_rejects_zero_exit_without_exact_complete_success(self):
        marker = "Test barrier passed\nFinished application barriers!\n"
        for code, stdout, stderr in (
            (0, "", ""), (0, "Finished application barriers!\n", ""),
            (0, "Test barrier passed\n", ""),
            (0, "Test barrier passed\nGave up waiting for application barriers!\n", ""),
            (0, "Test idle passed\nFinished application barriers!\n", ""),
            (0, "Test barrier passed\n" + marker, ""),
            (0, marker + "Error: diagnostic\n", ""), (0, marker, "diagnostic"),
            (0, marker, "\n"), (1, marker, ""), (False, marker, ""),
            (0, "x" * 20000 + marker, ""),
        ):
            device, readiness = Mock(spec=smoke.Device), {}
            device.adb.return_value = subprocess.CompletedProcess([], code, stdout, stderr)
            with self.subTest(code=code, stdout=stdout[-100:], stderr=stderr), \
                    patch.object(smoke.time, "monotonic", return_value=0), \
                    self.assertRaisesRegex(smoke.SmokeFailure, "barriers did not complete"):
                smoke.establish_interactive_readiness(device, readiness, 180)
            device.adb.assert_called_once_with(*smoke.FRAMEWORK_BARRIER, timeout=120, check=False)
            state = readiness["interactive"]
            self.assertFalse(state["ready"])
            self.assertEqual(stdout[-16384:], state["barrier"]["stdout_tail"])
            self.assertEqual(len(stdout) > 16384, state["barrier"]["stdout_tail_truncated"])
            self.assertNotIn("ui_hierarchy_observations", state)
            device.launch.assert_not_called()

    def test_interactive_barrier_accepts_ordered_pending_work_then_completed_home_evidence(self):
        for newline in ("\n", "\r\n"):
            device, readiness = Mock(spec=smoke.Device), {}
            answers = interactive_answers()
            answers[0].stdout = newline.join([
                "Test barrier failed due to 1101:com.android.systemui/u0a122 1 active, 2 pending",
                "Test barrier passed", "Waiting for application barriers, at 1 of 3...",
                "Finished application barriers!", ""])
            answers[2].returncode = 137  # The existing exact-marker/fresh-XML path remains required.
            device.adb.side_effect = answers
            with self.subTest(newline=newline), patch.object(smoke.time, "monotonic", return_value=0):
                smoke.establish_interactive_readiness(device, readiness, 180)
            state = readiness["interactive"]
            self.assertTrue(smoke.interactive_readiness_passes(state))
            self.assertEqual(5, device.adb.call_count)
            self.assertEqual({"attempted": 1, "completed": 1, "exit_137": 1}, state["ui_hierarchy_dumps"])
            self.assertEqual(["com.android.launcher3"], state["home_hierarchy"]["packages"])
            self.assertEqual(1, state["home_hierarchy"]["visible_home_nodes"])
            self.assertEqual(hashlib.sha256(answers[3].stdout.encode()).hexdigest(),
                             state["home_hierarchy"]["read_text_sha256"])
            device.launch.assert_not_called()

    def test_interactive_sequence_and_recorded_command_budgets_share_one_readiness_deadline(self):
        device, readiness, clock = Mock(spec=smoke.Device), {}, ReadinessClock()
        answers = iter(zip(interactive_answers(), (120, 150, 170, 178, 179)))

        def answer(*args, **kwargs):
            result, clock.now = next(answers)
            return result

        device.adb.side_effect = answer
        with patch.object(smoke.time, "monotonic", clock.monotonic):
            smoke.establish_interactive_readiness(device, readiness, 180)
        self.assertEqual([120, 30, 20, 10, 2], [c.kwargs["timeout"] for c in device.adb.call_args_list])
        state = readiness["interactive"]
        self.assertTrue(state["ready"])
        self.assertEqual(179, state["seconds"])
        commands = state["ui_hierarchy_observations"]["last_attempt"]["commands"]
        self.assertEqual([30, 20, 10], [commands[name]["timeout_seconds"] for name in ("remove", "dump", "read")])
        self.assertEqual(2, state["focus"]["timeout_seconds"])

    def test_interactive_timeout_retains_partial_barrier_and_never_proceeds_or_retries(self):
        device, readiness, clock = Mock(spec=smoke.Device), {}, ReadinessClock()
        original = subprocess.TimeoutExpired(["adb"], 1.5,
                                             output=b"x" * 20000 + b"Test barrier passed\n", stderr=b"partial")

        def timeout(*args, **kwargs):
            clock.now += kwargs["timeout"]
            raise original

        device.adb.side_effect = timeout
        with patch.object(smoke.time, "monotonic", clock.monotonic), self.assertRaises(subprocess.TimeoutExpired) as raised:
            smoke.establish_interactive_readiness(device, readiness, 1.5)
        self.assertIs(original, raised.exception)
        device.adb.assert_called_once_with(*smoke.FRAMEWORK_BARRIER, timeout=1.5, check=False)
        state = readiness["interactive"]
        self.assertFalse(state["ready"])
        self.assertEqual(1.5, state["seconds"])
        self.assertEqual(1.5, state["barrier"]["command_timeout_seconds"])
        self.assertEqual(16384, len(state["barrier"]["stdout_tail"]))
        self.assertTrue(state["barrier"]["stdout_tail_truncated"])
        self.assertEqual("partial", state["barrier"]["stderr"]["prefix"])
        self.assertNotIn("ui_hierarchy_observations", state)

    def test_interactive_success_arriving_at_deadline_cannot_accept_or_start_another_command(self):
        for stop_at in (0, 3, 4):
            device, readiness, clock = Mock(spec=smoke.Device), {}, ReadinessClock()
            answers = iter(enumerate(interactive_answers()))

            def answer(*args, **kwargs):
                index, result = next(answers)
                if index == stop_at:
                    clock.now = 1
                return result

            device.adb.side_effect = answer
            with self.subTest(stop_at=stop_at), patch.object(smoke.time, "monotonic", clock.monotonic), \
                    self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 1)
            self.assertFalse(readiness["interactive"]["ready"])
            self.assertEqual(stop_at + 1, device.adb.call_count)

    def test_interactive_empty_dump_137_fails_before_read_focus_or_first_app_case(self):
        device, receipt, clock = Mock(spec=smoke.Device), {"cases": [{"id": c, "status": "not_run"}
                                                                  for c in smoke.CASE_IDS]}, ReadinessClock()
        answers = interactive_answers()
        answers[2] = subprocess.CompletedProcess([], 137, "", "")
        device.adb.side_effect = [subprocess.CompletedProcess([], 0, expected[-1], "")
                                  for _, _, expected in smoke.GUEST_READINESS_COMMANDS] + answers
        with patch.object(smoke.time, "monotonic", clock.monotonic), self.assertRaisesRegex(smoke.SmokeFailure, "dump failed"):
            smoke.wait_for_guest_ready(device, receipt)
        self.assertEqual(12, device.adb.call_count)
        self.assertFalse(receipt["guest_readiness"]["ready"])
        state = receipt["guest_readiness"]["interactive"]
        attempt = state["ui_hierarchy_observations"]["first_failed_attempt"]
        self.assertEqual("dump", attempt["stage"])
        self.assertFalse(attempt["dump_completion_passed"])
        self.assertEqual({"remove", "dump"}, set(attempt["commands"]))
        self.assertTrue(all(c["status"] == "not_run" for c in receipt["cases"]))
        self.assertNotIn("ui_hierarchy_observations", receipt)
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_interactive_home_xml_cannot_override_anr_wrong_user_or_ambiguous_focus(self):
        clean = interactive_answers()[4].stdout
        for result in (
            subprocess.CompletedProcess([], 0, clean.replace(smoke.HOME_WINDOW, "Application Not Responding: com.android.systemui"), ""),
            subprocess.CompletedProcess([], 0, clean.replace("u0 ", "u10 "), ""),
            subprocess.CompletedProcess([], 0, clean + clean, ""),
            subprocess.CompletedProcess([], 0, clean.splitlines()[0] + "\n", ""),
            subprocess.CompletedProcess([], 0, clean + "*** SERVICE 'activity' DUMP TIMEOUT (3000ms) EXPIRED ***\n", ""),
            subprocess.CompletedProcess([], 0, clean + "Error dumping service info: failed\n", ""),
            subprocess.CompletedProcess([], 0, clean, "DUMP TIMEOUT"),
            subprocess.CompletedProcess([], 1, clean, ""),
            subprocess.CompletedProcess([], False, clean, ""),
            subprocess.CompletedProcess([], 0, "x" * 70000 + clean, ""),
        ):
            device, readiness = Mock(spec=smoke.Device), {}
            answers = interactive_answers()
            answers[4] = result
            device.adb.side_effect = answers
            with self.subTest(stdout=result.stdout[-250:], stderr=result.stderr), \
                    patch.object(smoke.time, "monotonic", return_value=0), self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertFalse(readiness["interactive"]["ready"])
            self.assertEqual(5, device.adb.call_count)
            self.assertEqual(1, readiness["interactive"]["home_hierarchy"]["visible_home_nodes"])

    def test_interactive_home_focus_cannot_override_missing_visible_home_or_unexpected_hierarchy(self):
        clean = interactive_answers()[3].stdout
        for raw in (clean.replace("com.android.launcher3", smoke.PACKAGE),
                    clean.replace("com.android.launcher3", "android"),
                    clean.replace('rotation="0"', 'rotation="1"'),
                    clean.replace("[0,0][100,100]", "[0,0][0,0]"),
                    clean.replace("</hierarchy>", '<node package="android" bounds="[0,0][100,100]" /></hierarchy>')):
            device, readiness = Mock(spec=smoke.Device), {}
            answers = interactive_answers()
            answers[3].stdout = raw
            device.adb.side_effect = answers
            with self.subTest(raw=raw), patch.object(smoke.time, "monotonic", return_value=0), \
                    self.assertRaises(smoke.SmokeFailure):
                smoke.establish_interactive_readiness(device, readiness, 180)
            self.assertFalse(readiness["interactive"]["ready"])

    def test_interactive_receipt_requires_complete_bound_commands_and_home_evidence(self):
        valid = ready_interactive()
        invalid = [None, {}, {"ready": True}]
        for key in ("barrier", "focus", "home_hierarchy", "ui_hierarchy_observations", "serial", "phase", "home_package"):
            changed = copy.deepcopy(valid)
            changed.pop(key)
            invalid.append(changed)
        for key, value in (("ready", False), ("serial", "emulator-5556"), ("phase", "after_installation"), ("error", "failed")):
            changed = copy.deepcopy(valid)
            changed[key] = value
            invalid.append(changed)
        for path, value in (
            (("barrier", "command_timeout_seconds"), 120),
            (("focus", "stdout_tail"), ""),
            (("home_hierarchy", "read_text_sha256"), "0" * 64),
            (("home_hierarchy", "visible_home_nodes"), True),
            (("ui_hierarchy_observations", "attempted"), 2),
            (("ui_hierarchy_observations", "first_failed_attempt"), {}),
            (("ui_hierarchy_observations", "last_attempt", "commands"), None),
            (("ui_hierarchy_observations", "last_attempt", "commands", "read"), None),
            (("ui_hierarchy_observations", "last_attempt", "commands", "read", "exit_code"), 1),
            (("ui_hierarchy_observations", "last_attempt", "commands", "dump", "exit_code"), False),
            (("ui_hierarchy_observations", "last_attempt", "commands", "dump", "stdout", "prefix"), ""),
        ):
            changed = copy.deepcopy(valid)
            target = changed
            for key in path[:-1]:
                target = target[key]
            target[path[-1]] = value
            invalid.append(changed)
        for state in invalid:
            with self.subTest(state=state):
                self.assertFalse(smoke.interactive_readiness_passes(state))

    def test_interactive_receipt_rejects_conflicting_stream_metadata(self):
        valid = ready_interactive()
        self.assertTrue(smoke.interactive_readiness_passes(valid))
        for size in (1199, 1200, 1201, 2399, 2400, 2401, 4096):
            answers = interactive_answers()
            home = answers[3].stdout
            answers[3].stdout = home.replace("</hierarchy>", " " * (size - len(home)) + "</hierarchy>")
            device, readiness = Mock(spec=smoke.Device), {}
            device.adb.side_effect = answers
            with self.subTest(valid_xml_characters=size), patch.object(smoke.time, "monotonic", return_value=0):
                smoke.establish_interactive_readiness(device, readiness, 180)
                self.assertTrue(smoke.interactive_readiness_passes(readiness["interactive"]))
        for path, value in (
            (("barrier", "stderr", "prefix"), "service failure"),
            (("focus", "stderr", "text_sha256"), "f" * 64),
            (("ui_hierarchy_observations", "last_attempt", "commands", "dump", "stdout", "text_sha256"), "0" * 64),
            (("ui_hierarchy_observations", "last_attempt", "commands", "dump", "stdout", "text_characters"), 0),
            (("ui_hierarchy_observations", "last_attempt", "commands", "read", "stdout", "available"), False),
            (("ui_hierarchy_observations", "last_attempt", "commands", "read", "stdout", "text_characters"), 0),
            (("ui_hierarchy_observations", "last_attempt", "commands", "read", "stderr", "prefix"), "read failed"),
        ):
            changed = copy.deepcopy(valid)
            target = changed
            for key in path[:-1]:
                target = target[key]
            target[path[-1]] = value
            with self.subTest(path=path):
                self.assertFalse(smoke.interactive_readiness_passes(changed))

    def test_interactive_receipt_rejects_misidentified_or_failed_only_probe(self):
        valid = ready_interactive()
        self.assertTrue(smoke.interactive_readiness_passes(valid))
        for key, value in (
            ("sequence", 2),
            ("error", {"type": "ParseError", "message": "syntax error: line 1, column 0"}),
        ):
            changed = copy.deepcopy(valid)
            changed["ui_hierarchy_observations"]["last_attempt"][key] = value
            with self.subTest(key=key):
                self.assertFalse(smoke.interactive_readiness_passes(changed))

    def test_readiness_failure_diagnostics_are_distinct_and_do_not_rescue_unrun_cases(self):
        device = Mock(spec=smoke.Device)
        device.adb.return_value = subprocess.CompletedProcess([], 0, "observed", "")
        receipt = {"guest_readiness": {"ready": False}, "error": "original readiness failure",
                   "cases": [{"id": c, "status": "not_run"} for c in smoke.CASE_IDS]}
        with patch.object(smoke.time, "monotonic", return_value=0):
            smoke.retain_case_failure_state(device, receipt, phase="after_guest_readiness_failure")
        self.assertNotIn("case_failure_observations", receipt)
        self.assertEqual("after_guest_readiness_failure", receipt["guest_readiness_failure_observations"]["phase"])
        self.assertEqual("original readiness failure", receipt["error"])
        self.assertFalse(receipt["guest_readiness"]["ready"])
        self.assertTrue(all(c["status"] == "not_run" for c in receipt["cases"]))
        self.assertEqual(8, device.adb.call_count)
        self.assertEqual([
            call("shell", "dumpsys", "-t", "3", "activity", "lastanr", timeout=5, check=False),
            call("shell", "dumpsys", "-t", "3", "activity", "lastanr-traces", timeout=5, check=False),
        ], device.adb.call_args_list[1:3])
        state = receipt["guest_readiness_failure_observations"]
        self.assertEqual("latest_global_records_not_automatically_package_bound", state["anr_record_scope"])
        self.assertEqual(["framework_log", "last_anr_state", "last_anr_traces", "package_pid",
                          "package_exit_history", "activity_stack", "package_processes", "low_memory_killer"],
                         list(state["checks"]))
        for name in ("last_anr_state", "last_anr_traces"):
            self.assertEqual("observed", state["checks"][name]["stdout_prefix"])
            self.assertEqual("observed", state["checks"][name]["stdout_tail"])
            self.assertFalse(state["checks"][name]["stdout_prefix_truncated"])
        self.assertTrue(all(c.kwargs["timeout"] == 5 for c in device.adb.call_args_list))
        device.launch.assert_not_called()

    def test_readiness_anr_records_keep_bounded_identity_and_tail_without_claiming_completeness(self):
        partial = b"ANR identity and first stack\n" + b"x" * 300000 + b"\xfffinal frame"
        decoded = partial.decode("utf-8", errors="replace")
        for failure in (subprocess.TimeoutExpired("dumpsys", 5, output=partial, stderr=b"partial error"),
                        smoke.SmokeFailure("Owned emulator process exited")):
            with self.subTest(failure=type(failure).__name__):
                device = Mock(spec=smoke.Device)
                device.adb.side_effect = [subprocess.CompletedProcess([], 0, "framework", ""),
                                         subprocess.CompletedProcess([], 1, decoded, "state unavailable"),
                                         failure] + [subprocess.CompletedProcess([], 0, "remaining", "")] * 5
                receipt = {"error": "original HOME failure", "guest_readiness": {"ready": False},
                           "cases": [{"id": c, "status": "not_run"} for c in smoke.CASE_IDS]}
                with patch.object(smoke.time, "monotonic", return_value=0):
                    smoke.retain_case_failure_state(device, receipt, phase="after_guest_readiness_failure")
                checks = receipt["guest_readiness_failure_observations"]["checks"]
                observed = checks["last_anr_state"]
                self.assertEqual(1, observed["exit_code"])
                self.assertEqual("state unavailable", observed["stderr"]["prefix"])
                for name in ("last_anr_state", "last_anr_traces"):
                    item = checks[name]
                    if name == "last_anr_traces" and isinstance(failure, smoke.SmokeFailure):
                        self.assertEqual("Owned emulator process exited", item["error"])
                        self.assertNotIn("stdout_prefix", item)
                        self.assertNotIn("exit_code", item)
                        continue
                    self.assertEqual(131072, item["stdout_prefix_retained_character_limit"])
                    self.assertEqual(decoded[:131072], item["stdout_prefix"])
                    self.assertEqual(decoded[-131072:], item["stdout_tail"])
                    self.assertTrue(item["stdout_prefix_truncated"])
                    self.assertTrue(item["stdout_tail_truncated"])
                    self.assertEqual(len(decoded), item["stdout"]["text_characters"])
                    self.assertEqual(hashlib.sha256(decoded.encode("utf-8")).hexdigest(), item["stdout"]["text_sha256"])
                    if name == "last_anr_traces":
                        self.assertEqual(5, item["command_timeout_seconds"])
                        self.assertTrue(item["stdout"]["decoded_from_bytes"])
                        self.assertEqual("partial error", item["stderr"]["prefix"])
                        self.assertNotIn("exit_code", item)
                self.assertEqual("remaining", checks["low_memory_killer"]["stdout_tail"])
                self.assertNotIn("stdout_prefix", checks["framework_log"])
                self.assertEqual(8, device.adb.call_count)
                self.assertEqual(8, len({c.args for c in device.adb.call_args_list}))
                self.assertEqual("original HOME failure", receipt["error"])
                self.assertFalse(receipt["guest_readiness"]["ready"])
                self.assertTrue(all(c["status"] == "not_run" for c in receipt["cases"]))
                device.launch.assert_not_called()

    def test_readiness_anr_records_share_the_existing_deadline_and_list_unattempted_reads(self):
        receipt, clock, device = {"error": "original HOME failure"}, ReadinessClock(), Mock(spec=smoke.Device)

        def read(*args, **kwargs):
            clock.now += min(4.5, kwargs["timeout"])
            raise subprocess.TimeoutExpired(args, kwargs["timeout"], output=b"partial", stderr=b"offline")

        device.adb.side_effect = read
        with patch.object(smoke.time, "monotonic", clock.monotonic):
            smoke.retain_case_failure_state(device, receipt, phase="after_guest_readiness_failure")
        state = receipt["guest_readiness_failure_observations"]
        self.assertEqual(20, state["seconds"])
        self.assertTrue(state["deadline_reached"])
        self.assertEqual([5, 5, 5, 5, 2], [c.kwargs["timeout"] for c in device.adb.call_args_list])
        self.assertEqual(["activity_stack", "package_processes", "low_memory_killer"], state["unattempted_checks"])
        self.assertEqual("original HOME failure", receipt["error"])
        for name in ("last_anr_state", "last_anr_traces"):
            self.assertEqual("partial", state["checks"][name]["stdout_prefix"])
            self.assertEqual("partial", state["checks"][name]["stdout_tail"])
            self.assertFalse(state["checks"][name]["stdout_prefix_truncated"])
            self.assertNotIn("exit_code", state["checks"][name])
        device.launch.assert_not_called()

    def test_actual_readiness_failure_handler_preserves_original_error_when_diagnostics_raise(self):
        import ast
        import inspect

        tree = ast.parse(inspect.getsource(smoke.main))
        handler = next(n for n in ast.walk(tree) if isinstance(n, ast.Try)
                       and len(n.body) == 1 and isinstance(n.body[0], ast.Expr)
                       and isinstance(n.body[0].value, ast.Call)
                       and isinstance(n.body[0].value.func, ast.Name)
                       and n.body[0].value.func.id == "wait_for_guest_ready")
        program = compile(ast.fix_missing_locations(ast.Module(body=[handler], type_ignores=[])), "readiness-handler", "exec")
        for diagnostic_error in (None, RuntimeError("diagnostic failure")):
            original, receipt, device = smoke.SmokeFailure("original readiness failure"), {}, object()
            readiness = Mock(side_effect=original)
            diagnostic = Mock(side_effect=diagnostic_error)
            namespace = {"wait_for_guest_ready": readiness, "retain_case_failure_state": diagnostic,
                         "bounded_text": smoke.bounded_text, "device": device, "receipt": receipt}
            with self.subTest(diagnostic_error=diagnostic_error), self.assertRaises(smoke.SmokeFailure) as raised:
                exec(program, namespace)
            self.assertIs(original, raised.exception)
            diagnostic.assert_called_once_with(device, receipt, phase="after_guest_readiness_failure")
            self.assertEqual(diagnostic_error is not None, "guest_readiness_diagnostics_error" in receipt)

    def test_software_mode_is_explicit_and_never_uses_kvm_or_changes_host_access(self):
        with patch.dict(os.environ, {"PYAI_EMULATOR_MODE": "software"}), \
                patch.object(smoke, "check_kvm_access") as kvm, \
                patch.object(smoke, "command") as command, patch("sys.stdout", new_callable=io.StringIO):
            self.assertEqual({"mode": "software", "accel_argument": "off", "boot_timeout_seconds": 900,
                              "unsupported_software_opt_in": True}, smoke.emulation_settings())
            kvm.assert_not_called()
            command.assert_not_called()

    def test_default_hardware_mode_cannot_fall_back_after_denied_access(self):
        with patch.dict(os.environ, {}, clear=True), \
                patch.object(smoke, "check_kvm_access", side_effect=smoke.SmokeFailure("Access denied")) as kvm:
            with self.assertRaisesRegex(smoke.SmokeFailure, "Access denied"):
                smoke.emulation_settings()
            kvm.assert_called_once_with()

    def test_unknown_emulation_mode_fails_before_any_host_probe(self):
        with patch.dict(os.environ, {"PYAI_EMULATOR_MODE": "automatic"}), \
                patch.object(smoke, "check_kvm_access") as kvm:
            with self.assertRaisesRegex(smoke.SmokeFailure, "Unknown emulator mode"):
                smoke.emulation_settings()
            kvm.assert_not_called()

    def test_kvm_preflight_rejects_missing_regular_and_symlink_devices(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            regular = root / "regular"
            regular.touch()
            link = root / "link"
            link.symlink_to(regular)
            with patch.object(smoke.os, "access") as access, patch.object(smoke, "command") as command, \
                    patch("sys.stdout", new_callable=io.StringIO):
                for device in (root / "missing", regular, link):
                    with self.subTest(device=device.name), self.assertRaises(smoke.SmokeFailure):
                        smoke.check_kvm_access(device)
                access.assert_not_called()
                command.assert_not_called()

    def test_kvm_metadata_permission_error_fails_without_access_changes(self):
        with patch.object(Path, "lstat", side_effect=PermissionError), \
                patch.object(smoke.os, "access") as access, patch.object(smoke.os, "chown") as chown, \
                patch.object(smoke.os, "chmod") as chmod, patch.object(smoke, "command") as command, \
                patch("sys.stdout", new_callable=io.StringIO):
            with self.assertRaisesRegex(smoke.SmokeFailure, "absent or unreadable"):
                smoke.check_kvm_access()
            access.assert_not_called()
            chown.assert_not_called()
            chmod.assert_not_called()
            command.assert_not_called()

    def test_kvm_denied_access_fails_without_attempting_permission_repair(self):
        metadata = os.stat_result((stat.S_IFCHR | 0o660, 1, 1, 1, 1001, 108, 0, 0, 0, 0))
        with patch.object(Path, "lstat", return_value=metadata), \
                patch.object(smoke.os, "access", return_value=False) as access, \
                patch.object(smoke.os, "chown") as chown, patch.object(smoke.os, "chmod") as chmod, \
                patch.object(smoke, "command") as command, patch("sys.stdout", new_callable=io.StringIO):
            with self.assertRaisesRegex(smoke.SmokeFailure, "read/write access is unavailable"):
                smoke.check_kvm_access()
            access.assert_called_once_with(Path("/dev/kvm"), os.R_OK | os.W_OK, effective_ids=True)
            chown.assert_not_called()
            chmod.assert_not_called()
            command.assert_not_called()

    def test_kvm_existing_character_device_access_is_accepted_without_commands(self):
        metadata = os.stat_result((stat.S_IFCHR | 0o660, 1, 1, 1, 1001, 108, 0, 0, 0, 0))
        with patch.object(Path, "lstat", return_value=metadata), \
                patch.object(smoke.os, "access", return_value=True) as access, \
                patch.object(smoke.os, "chown") as chown, patch.object(smoke.os, "chmod") as chmod, \
                patch.object(smoke, "command") as command, patch("sys.stdout", new_callable=io.StringIO) as output:
            smoke.check_kvm_access()
            access.assert_called_once_with(Path("/dev/kvm"), os.R_OK | os.W_OK, effective_ids=True)
            self.assertIn("mode=crw-rw---- owner=1001 group=108", output.getvalue())
            chown.assert_not_called()
            chmod.assert_not_called()
            command.assert_not_called()

    def test_only_exact_owned_avd_identity_is_accepted(self):
        name = "pyai_smoke_" + "a" * 32
        smoke.validate_target(smoke.SERIAL, "1\n", name + "\nOK\n", name)
        for serial, qemu, actual, expected in (
            ("physical-device", "1", name + "\nOK", name),
            (smoke.SERIAL, "0", name + "\nOK", name),
            (smoke.SERIAL, "1", "someone_else\nOK", name),
            (smoke.SERIAL, "1", name + "\nOK\nextra", name),
            (smoke.SERIAL, "1", "shared\nOK", "shared"),
        ):
            with self.subTest(serial=serial, actual=actual), self.assertRaises(smoke.SmokeFailure):
                smoke.validate_target(serial, qemu, actual, expected)

    def test_local_provisioning_is_rejected_before_any_command(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "false", "RUNNER_ENVIRONMENT": "self-hosted"}), \
                patch.object(smoke, "command") as command:
            with self.assertRaisesRegex(smoke.SmokeFailure, "disposable GitHub-hosted"):
                smoke.main()
            command.assert_not_called()

    def test_launch_records_separate_output_without_relaxing_success_requirement(self):
        for status, stdout, stderr, accepted in (
            (0, "Status: ok\n", "", True),
            (0, "Status: timeout\n", "diagnostic stderr", False),
            (0, "Status: ok\nError: activity failed\n", "", False),
            (1, "Status: ok\n", "command failed", False),
        ):
            with self.subTest(status=status, stdout=stdout):
                receipt = {}
                device = smoke.Device(Path("adb"), {}, Mock(), "unused", receipt)
                with patch.object(device, "verify_identity") as identity, patch.object(
                        device, "adb", return_value=subprocess.CompletedProcess([], status, stdout, stderr)) as adb:
                    if accepted:
                        device.launch()
                    else:
                        with self.assertRaises(smoke.SmokeFailure):
                            device.launch()
                    identity.assert_called_once_with()
                    adb.assert_called_once_with("shell", "am", "start", "-W", "-n",
                                                smoke.PACKAGE + "/" + smoke.ACTIVITY, check=False)
                attempt = receipt["activity_launches"][0]
                self.assertEqual(accepted, attempt["check_passed"])
                self.assertEqual(status, attempt["exit_code"])
                self.assertEqual(stdout, attempt["stdout_tail"])
                self.assertEqual(stderr, attempt["stderr_tail"])

    def test_launch_command_timeout_retains_bounded_partial_streams_and_fails(self):
        receipt = {}
        device = smoke.Device(Path("adb"), {}, Mock(), "unused", receipt)
        error = subprocess.TimeoutExpired("am", 30, output=b"x" * 7000, stderr=b"partial error")
        with patch.object(device, "verify_identity"), patch.object(device, "adb", side_effect=error):
            with self.assertRaises(subprocess.TimeoutExpired) as raised:
                device.launch()
        self.assertIs(error, raised.exception)
        attempt = receipt["activity_launches"][0]
        self.assertFalse(attempt["check_passed"])
        self.assertEqual(30, attempt["command_timeout_seconds"])
        self.assertEqual("x" * 6000, attempt["stdout_tail"])
        self.assertEqual("partial error", attempt["stderr_tail"])
        self.assertNotIn("exit_code", attempt)

    def test_failure_diagnostics_are_bounded_and_cannot_mask_original_case_failure(self):
        for log_result in (subprocess.CompletedProcess([], 1, "x" * 140000, "log failed"),
                           subprocess.TimeoutExpired("logcat", 20)):
            with self.subTest(log_result=type(log_result).__name__), tempfile.TemporaryDirectory() as temporary:
                receipt = {"cases": [{"id": name, "status": "not_run"} for name in smoke.CASE_IDS]}
                device = Mock(spec=smoke.Device)
                original = smoke.SmokeFailure("Original launch failure")
                device.launch.side_effect = original
                device.adb.side_effect = ([log_result] if isinstance(log_result, Exception) else None)
                device.adb.return_value = log_result
                with patch.object(smoke.Ui, "checkpoint", side_effect=smoke.SmokeFailure("Capture failed")), \
                        patch.object(smoke, "retain_case_failure_state") as state:
                    with self.assertRaises(smoke.SmokeFailure) as raised:
                        smoke.exercise(device, Path(temporary), receipt)
                state.assert_called_once_with(device, receipt)
                self.assertIs(original, raised.exception)
                self.assertEqual("failed", receipt["cases"][0]["status"])
                self.assertTrue(all(row["status"] == "not_run" for row in receipt["cases"][1:]))
                self.assertEqual("Capture failed", receipt["failure_checkpoint_error"])
                args, kwargs = device.adb.call_args
                self.assertEqual("logcat", args[0])
                self.assertIn("400", args)
                self.assertEqual({"timeout": 20, "check": False}, kwargs)
                if isinstance(log_result, Exception):
                    self.assertIn("timed out", receipt["failure_logcat"]["error"])
                    self.assertFalse((Path(temporary) / "failure-logcat.txt").exists())
                else:
                    self.assertEqual("x" * 131072, (Path(temporary) / "failure-logcat.txt").read_text())
                    self.assertEqual(1, receipt["failure_logcat"]["exit_code"])
                    self.assertEqual("log failed", receipt["failure_logcat"]["stderr_tail"])

    def test_failed_case_observations_read_only_owned_package_and_framework_state(self):
        receipt = {"status": "failed", "error": "original launch timeout"}
        device = Mock(spec=smoke.Device)
        device.adb.return_value = subprocess.CompletedProcess([], 1, "diagnostic output", "unavailable")
        smoke.retain_case_failure_state(device, receipt)
        calls = device.adb.call_args_list
        self.assertEqual(6, len(calls))
        log_args = calls[0].args
        self.assertEqual(("logcat", "-b", "main", "-b", "system", "-b", "crash", "-b", "events",
                          "-d", "-v", "threadtime", "-t", "2000"), log_args[:14])
        self.assertEqual("*:S", log_args[-1])
        for tag in ("lowmemorykiller:I", "am_proc_start:I", "am_proc_died:I", "am_kill:I", "am_anr:I"):
            self.assertIn(tag, log_args)
        self.assertEqual([
            call("shell", "pidof", smoke.PACKAGE, timeout=5, check=False),
            call("shell", "dumpsys", "-t", "3", "activity", "exit-info", smoke.PACKAGE,
                 timeout=5, check=False),
            call("shell", "dumpsys", "-t", "3", "activity", "activities", timeout=5, check=False),
            call("shell", "dumpsys", "-t", "3", "activity", "processes", smoke.PACKAGE,
                 timeout=5, check=False),
            call("shell", "dumpsys", "-t", "3", "activity", "lmk", timeout=5, check=False),
        ], calls[1:])
        self.assertEqual({"timeout": 5, "check": False}, calls[0].kwargs)
        state = receipt["case_failure_observations"]
        self.assertEqual("after_failure_checkpoint", state["phase"])
        self.assertEqual(smoke.SERIAL, state["serial"])
        self.assertEqual(smoke.PACKAGE, state["package"])
        self.assertEqual("original launch timeout", receipt["error"])
        self.assertEqual("failed", receipt["status"])
        for observed in state["checks"].values():
            self.assertEqual(1, observed["exit_code"])
            self.assertEqual("diagnostic output", observed["stdout_tail"])
            self.assertEqual("unavailable", observed["stderr"]["prefix"])
            self.assertFalse(observed["stdout_tail_truncated"])
        device.launch.assert_not_called()
        device.shell.assert_not_called()

    def test_failed_case_observations_bound_text_and_keep_timeout_partials(self):
        receipt = {}
        device = Mock(spec=smoke.Device)
        partial = b"x" * 140000 + b"\xfflast"
        error = subprocess.TimeoutExpired("logcat", 5, output=partial, stderr=b"partial error")
        device.adb.side_effect = [error] + [subprocess.CompletedProcess([], 0, "y" * 40000, "")] * 5
        smoke.retain_case_failure_state(device, receipt)
        observed = receipt["case_failure_observations"]["checks"]["framework_log"]
        decoded = partial.decode("utf-8", errors="replace")
        self.assertEqual(5, observed["command_timeout_seconds"])
        self.assertNotIn("exit_code", observed)
        self.assertEqual(decoded[-131072:], observed["stdout_tail"])
        self.assertTrue(observed["stdout_tail_truncated"])
        self.assertTrue(observed["stdout"]["decoded_from_bytes"])
        self.assertEqual(hashlib.sha256(decoded.encode("utf-8")).hexdigest(), observed["stdout"]["text_sha256"])
        self.assertEqual("partial error", observed["stderr"]["prefix"])
        for name, check in receipt["case_failure_observations"]["checks"].items():
            if name != "framework_log":
                self.assertEqual("y" * 32768, check["stdout_tail"])
                self.assertTrue(check["stdout_tail_truncated"])

    def test_failed_case_observations_share_one_deadline_and_list_unattempted_reads(self):
        for delay, expected_timeouts, skipped in (
                (5, [5, 5, 5, 5], ["package_processes", "low_memory_killer"]),
                (4.5, [5, 5, 5, 5, 2], ["low_memory_killer"])):
            with self.subTest(delay=delay):
                receipt, clock = {"status": "failed", "error": "original"}, ReadinessClock()
                device = Mock(spec=smoke.Device)

                def timeout(*args, **kwargs):
                    clock.now += min(delay, kwargs["timeout"])
                    raise subprocess.TimeoutExpired(args, kwargs["timeout"], output=b"partial", stderr=b"offline")

                device.adb.side_effect = timeout
                with patch.object(smoke.time, "monotonic", clock.monotonic):
                    smoke.retain_case_failure_state(device, receipt)
                state = receipt["case_failure_observations"]
                self.assertEqual(20, state["seconds"])
                self.assertTrue(state["deadline_reached"])
                self.assertEqual(skipped, state["unattempted_checks"])
                self.assertEqual(expected_timeouts, [item.kwargs["timeout"] for item in device.adb.call_args_list])
                self.assertEqual("original", receipt["error"])
                for observed in state["checks"].values():
                    self.assertEqual("partial", observed["stdout_tail"])
                    self.assertEqual("offline", observed["stderr"]["prefix"])
                    self.assertNotIn("exit_code", observed)

    def test_failed_case_observations_keep_owned_process_errors_without_retries(self):
        receipt = {"status": "failed", "error": "original"}
        device = Mock(spec=smoke.Device)
        device.adb.side_effect = smoke.SmokeFailure("Owned emulator process exited")
        smoke.retain_case_failure_state(device, receipt)
        self.assertEqual(6, device.adb.call_count)
        self.assertEqual(6, len({item.args for item in device.adb.call_args_list}))
        self.assertTrue(all(item["error"] == "Owned emulator process exited"
                            for item in receipt["case_failure_observations"]["checks"].values()))
        self.assertEqual("original", receipt["error"])
        device.launch.assert_not_called()

    def test_case_state_follows_failed_checkpoint_without_replacing_initial_log_or_failure(self):
        with tempfile.TemporaryDirectory() as temporary:
            receipt = {"cases": [{"id": name, "status": "not_run"} for name in smoke.CASE_IDS]}
            device = Mock(spec=smoke.Device)
            original = smoke.SmokeFailure("Original launch timeout")
            device.launch.side_effect = original
            phases = []

            def read(*args, **kwargs):
                if args[0] == "logcat":
                    phases.append("initial_log" if "400" in args else "later_log")
                return subprocess.CompletedProcess([], 0, phases[-1], "")

            def checkpoint(name):
                self.assertEqual("failure", name)
                self.assertEqual("initial_log", (Path(temporary) / "failure-logcat.txt").read_text())
                phases.append("checkpoint")
                raise smoke.SmokeFailure("Empty dump 137")

            device.adb.side_effect = read
            with patch.object(smoke.Ui, "checkpoint", side_effect=checkpoint):
                with self.assertRaises(smoke.SmokeFailure) as raised:
                    smoke.exercise(device, Path(temporary), receipt)
            self.assertIs(original, raised.exception)
            self.assertEqual(["initial_log", "checkpoint", "later_log"], phases)
            self.assertEqual("initial_log", (Path(temporary) / "failure-logcat.txt").read_text())
            self.assertEqual("later_log", receipt["case_failure_observations"]["checks"]["framework_log"]["stdout_tail"])
            self.assertEqual("Empty dump 137", receipt["failure_checkpoint_error"])
            self.assertEqual("failed", receipt["cases"][0]["status"])
            self.assertTrue(all(row["status"] == "not_run" for row in receipt["cases"][1:]))

    def test_unexpected_case_state_error_cannot_mask_original_case_failure(self):
        receipt = {"cases": [{"id": name, "status": "not_run"} for name in smoke.CASE_IDS]}
        device = Mock(spec=smoke.Device)
        original = smoke.SmokeFailure("Original launch timeout")
        device.launch.side_effect = original

        def fail_after_observation(device, receipt):
            receipt["case_failure_observations"] = {"phase": "after_failure_checkpoint"}
            raise OSError("Unexpected diagnostic error")

        with patch.object(smoke, "retain_failure_log"), patch.object(smoke.Ui, "checkpoint"), \
                patch.object(smoke, "retain_case_failure_state", side_effect=fail_after_observation):
            with self.assertRaises(smoke.SmokeFailure) as raised:
                smoke.exercise(device, Path("unused"), receipt)
        self.assertIs(original, raised.exception)
        self.assertEqual("Unexpected diagnostic error", receipt["case_failure_observations"]["error"])
        self.assertEqual("after_failure_checkpoint", receipt["case_failure_observations"]["phase"])
        self.assertEqual("failed", receipt["cases"][0]["status"])
        self.assertTrue(all(row["status"] == "not_run" for row in receipt["cases"][1:]))

    def test_ambiguous_controls_are_not_guessed(self):
        root = ET.Element("hierarchy")
        root.extend([node("Delete local draft", smoke.BUTTON), node("Delete local draft", smoke.BUTTON)])
        with self.assertRaisesRegex(smoke.SmokeFailure, "Ambiguous"):
            smoke.single_match(root, lambda item: item.get("text") == "Delete local draft")

    def test_other_packages_and_invisible_nodes_cannot_be_selected(self):
        root = ET.Element("hierarchy")
        root.extend([node("Save", package="another.application"), node("Save", box="[0,0][0,0]")])
        self.assertIsNone(smoke.single_match(root, lambda item: item.get("text") == "Save"))

    def test_editor_requires_the_observed_label_adjacency(self):
        root = ET.Element("hierarchy")
        container = ET.SubElement(root, "node")
        label, field = node(smoke.TITLE_LABEL), node("Synthetic", smoke.EDITOR)
        container.extend([label, field])
        self.assertIs(smoke.labelled_editor(root, smoke.TITLE_LABEL), field)
        container.insert(1, node("Unrelated control"))
        self.assertIsNone(smoke.labelled_editor(root, smoke.TITLE_LABEL))

    def test_dump_requires_removal_then_fresh_xml_and_records_completed_137(self):
        path = smoke.UI_DUMP_PATH
        raw = '<hierarchy rotation="0"><node package="' + smoke.PACKAGE + '" /></hierarchy>'
        for status in (0, 137):
            with self.subTest(status=status):
                device, receipt = Mock(spec=smoke.Device), {}
                device.adb.side_effect = [
                    subprocess.CompletedProcess([], 0, "", ""),
                    subprocess.CompletedProcess([], status, "UI hierchary dumped to: " + path + "\n", ""),
                    subprocess.CompletedProcess([], 0, raw, ""),
                ]
                root = smoke.Ui(device, Path("unused"), receipt).snapshot()
                self.assertEqual("hierarchy", root.tag)
                self.assertEqual([
                    call.adb("shell", "rm", "-f", path, timeout=30, check=False),
                    call.adb("shell", "uiautomator", "dump", path, timeout=20, check=False),
                    call.adb("exec-out", "cat", path, timeout=30, check=False),
                ], device.mock_calls)
                self.assertEqual({"attempted": 1, "completed": 1, "exit_137": int(status == 137)},
                                 receipt["ui_hierarchy_dumps"])

    def test_failed_prior_dump_removal_cannot_reuse_stale_xml(self):
        device, receipt = Mock(spec=smoke.Device), {}
        original = smoke.SmokeFailure("Dump removal failed")
        device.adb.side_effect = original
        with self.assertRaisesRegex(smoke.SmokeFailure, "removal failed"):
            smoke.Ui(device, Path("unused"), receipt).snapshot()
        device.adb.assert_called_once_with("shell", "rm", "-f", smoke.UI_DUMP_PATH, timeout=30, check=False)
        self.assertEqual(0, receipt["ui_hierarchy_dumps"]["completed"])
        self.assertEqual(0, receipt["ui_hierarchy_dumps"]["attempted"])
        self.assertEqual("remove", receipt["ui_hierarchy_observations"]["first_failed_attempt"]["stage"])

    def test_unrelated_dump_failure_or_inexact_completion_is_rejected(self):
        marker = "UI hierchary dumped to: " + smoke.UI_DUMP_PATH
        for status, stdout, stderr in (
            (1, marker, ""), (137, "", ""), (137, marker, "Killed"),
            (137, marker + "\nERROR: dump failed", ""),
            (137, "UI hierchary dumped to: /sdcard/pyai-smoke-window.xml", ""),
            (137, "UI hierchary dumped to: /sdcard/another.xml", ""),
            (0, "", ""), (0, "ERROR: could not get idle state.", ""),
            (0, marker, "ERROR: null root node returned"),
            (0, marker + "\nERROR: dump failed", ""),
            (0, "UI hierchary dumped to: /sdcard/another.xml", ""),
        ):
            with self.subTest(status=status, stdout=stdout, stderr=stderr):
                device, receipt = Mock(spec=smoke.Device), {}
                device.adb.side_effect = [subprocess.CompletedProcess([], 0, "", ""),
                                           subprocess.CompletedProcess([], status, stdout, stderr)]
                with self.assertRaisesRegex(smoke.SmokeFailure, "UI hierarchy dump failed"):
                    smoke.Ui(device, Path("unused"), receipt).snapshot()
                self.assertEqual(2, device.adb.call_count)
                self.assertEqual(0, receipt["ui_hierarchy_dumps"]["completed"])
                failed = receipt["ui_hierarchy_observations"]["first_failed_attempt"]
                self.assertEqual("dump", failed["stage"])
                self.assertFalse(failed["dump_completion_passed"])
                self.assertNotIn("read", failed["commands"])
                self.assertEqual(stdout, failed["commands"]["dump"]["stdout"]["prefix"])

    def test_completion_message_cannot_replace_missing_truncated_or_invalid_xml(self):
        marker = "UI hierchary dumped to: " + smoke.UI_DUMP_PATH
        for raw in (None, "", '<hierarchy rotation="0"><node>',
                    '<other><node /></other>', '<hierarchy rotation="0" />',
                    '<hierarchy rotation="9"><node /></hierarchy>'):
            with self.subTest(raw=raw):
                device, receipt = Mock(spec=smoke.Device), {}
                read = (smoke.SmokeFailure("Fresh dump missing") if raw is None else
                        subprocess.CompletedProcess([], 0, raw, ""))
                device.adb.side_effect = [subprocess.CompletedProcess([], 0, "", ""),
                                           subprocess.CompletedProcess([], 137, marker, ""), read]
                with self.assertRaises((smoke.SmokeFailure, ET.ParseError)):
                    smoke.Ui(device, Path("unused"), receipt).snapshot()
                self.assertEqual(0, receipt["ui_hierarchy_dumps"]["completed"])
                self.assertEqual(0, receipt["ui_hierarchy_dumps"]["exit_137"])

    def test_capture_keeps_first_parse_input_separate_from_later_valid_hierarchies(self):
        device, receipt = Mock(spec=smoke.Device), {}
        marker = "UI hierchary dumped to: " + smoke.UI_DUMP_PATH
        valid = '<hierarchy rotation="0"><node package="' + smoke.PACKAGE + '" /></hierarchy>'
        malformed = "unexpected leading output\n" + valid
        results = lambda raw: [subprocess.CompletedProcess([], 0, "", ""),
                               subprocess.CompletedProcess([], 0, marker, ""),
                               subprocess.CompletedProcess([], 0, raw, "")]
        device.adb.side_effect = results(malformed) + results(valid) * 9
        try:
            ET.fromstring(malformed)
        except ET.ParseError as error:
            original = error
        ui = smoke.Ui(device, Path("unused"), receipt)
        with patch.object(smoke.ET, "fromstring", side_effect=original) as parse:
            with self.assertRaises(ET.ParseError) as raised:
                ui.snapshot()
            self.assertIs(original, raised.exception)
            parse.assert_called_once_with(malformed)
        for _ in range(9):
            self.assertEqual("hierarchy", ui.snapshot().tag)
        observed = receipt["ui_hierarchy_observations"]
        failed = observed["first_failed_attempt"]
        self.assertEqual(1, failed["sequence"])
        self.assertEqual("parse", failed["stage"])
        self.assertFalse(failed["completed"])
        self.assertEqual({"type": "ParseError", "message": str(original), "code": original.code,
                          "position": original.position}, failed["error"])
        raw = failed["commands"]["read"]["stdout"]
        self.assertEqual(malformed, raw["prefix"])
        self.assertEqual(malformed, raw["suffix"])
        self.assertEqual(len(malformed), raw["text_characters"])
        self.assertEqual(hashlib.sha256(malformed.encode("utf-8")).hexdigest(), raw["text_sha256"])
        self.assertFalse(raw["edges_truncated"])
        self.assertEqual(10, observed["attempted"])
        self.assertEqual(list(range(3, 11)), [row["sequence"] for row in observed["recent_attempts"]])
        self.assertEqual(10, observed["last_attempt"]["sequence"])
        self.assertTrue(observed["last_attempt"]["completed"])
        self.assertNotIn("error", observed["last_attempt"])
        self.assertEqual({"attempted": 10, "completed": 9, "exit_137": 0}, receipt["ui_hierarchy_dumps"])
        self.assertEqual(30, device.adb.call_count)

    def test_capture_timeouts_and_process_errors_keep_bounded_original_observations(self):
        marker = "UI hierchary dumped to: " + smoke.UI_DUMP_PATH
        for index, (stage, budget) in enumerate((("remove", 30), ("dump", 20), ("read", 30))):
            for original in (subprocess.TimeoutExpired("adb", budget, output=b"\xff" + b"x" * 5000,
                                                       stderr=b"stderr" * 700),
                             smoke.SmokeFailure("Owned emulator process exited")):
                with self.subTest(stage=stage, error=type(original).__name__):
                    device, receipt = Mock(spec=smoke.Device), {}
                    preceding = [subprocess.CompletedProcess([], 0, "", ""),
                                 subprocess.CompletedProcess([], 0, marker, "")]
                    device.adb.side_effect = preceding[:index] + [original]
                    with self.assertRaises(type(original)) as raised:
                        smoke.Ui(device, Path("unused"), receipt).snapshot()
                    self.assertIs(original, raised.exception)
                    self.assertEqual(index + 1, device.adb.call_count)
                    failed = receipt["ui_hierarchy_observations"]["first_failed_attempt"]
                    self.assertEqual(stage, failed["stage"])
                    self.assertFalse(failed["completed"])
                    command = failed["commands"][stage]
                    self.assertEqual(budget, command["timeout_seconds"])
                    self.assertNotIn("exit_code", command)
                    if isinstance(original, subprocess.TimeoutExpired):
                        self.assertEqual(budget, command["command_timeout_seconds"])
                        for stream in ("stdout", "stderr"):
                            raw = getattr(original, stream).decode("utf-8", errors="replace")
                            value = command[stream]
                            self.assertTrue(value["decoded_from_bytes"])
                            self.assertTrue(value["edges_truncated"])
                            self.assertEqual(1200, len(value["prefix"]))
                            self.assertEqual(1200, len(value["suffix"]))
                            self.assertEqual(len(raw), value["text_characters"])
                            self.assertEqual(hashlib.sha256(raw.encode("utf-8")).hexdigest(), value["text_sha256"])
                    else:
                        self.assertEqual(str(original), command["error"])
                    self.assertEqual(0, receipt["ui_hierarchy_dumps"]["completed"])

    def test_nonzero_removal_or_read_cannot_accept_xml_like_output(self):
        marker = "UI hierchary dumped to: " + smoke.UI_DUMP_PATH
        valid = '<hierarchy rotation="0"><node /></hierarchy>'
        for stage, results in (
            ("remove", [subprocess.CompletedProcess([], 1, valid, "removal failed")]),
            ("read", [subprocess.CompletedProcess([], 0, "", ""),
                       subprocess.CompletedProcess([], 0, marker, ""),
                       subprocess.CompletedProcess([], 1, valid, "read failed")]),
        ):
            with self.subTest(stage=stage):
                device, receipt = Mock(spec=smoke.Device), {}
                device.adb.side_effect = results
                with patch.object(smoke.ET, "fromstring") as parse, self.assertRaises(smoke.SmokeFailure):
                    smoke.Ui(device, Path("unused"), receipt).snapshot()
                parse.assert_not_called()
                self.assertEqual(len(results), device.adb.call_count)
                failed = receipt["ui_hierarchy_observations"]["first_failed_attempt"]
                self.assertEqual(stage, failed["stage"])
                self.assertEqual(1, failed["commands"][stage]["exit_code"])
                self.assertEqual(valid, failed["commands"][stage]["stdout"]["prefix"])
                self.assertEqual(0, receipt["ui_hierarchy_dumps"]["completed"])

    def test_zero_exit_read_with_diagnostic_stderr_cannot_accept_valid_xml(self):
        marker = "UI hierchary dumped to: " + smoke.UI_DUMP_PATH
        valid = '<hierarchy rotation="0"><node /></hierarchy>'
        diagnostic = "cat: read error\n"
        device, receipt = Mock(spec=smoke.Device), {}
        device.adb.side_effect = [subprocess.CompletedProcess([], 0, "", ""),
                                 subprocess.CompletedProcess([], 0, marker, ""),
                                 subprocess.CompletedProcess([], 0, valid, diagnostic)]
        with patch.object(smoke.ET, "fromstring") as parse, self.assertRaisesRegex(
                smoke.SmokeFailure, "Fresh UI hierarchy read failed"):
            smoke.Ui(device, Path("unused"), receipt).snapshot()
        parse.assert_not_called()
        self.assertEqual(3, device.adb.call_count)
        failed = receipt["ui_hierarchy_observations"]["first_failed_attempt"]
        self.assertEqual("read", failed["stage"])
        self.assertEqual(0, failed["commands"]["read"]["exit_code"])
        self.assertEqual(valid, failed["commands"]["read"]["stdout"]["prefix"])
        self.assertEqual(diagnostic, failed["commands"]["read"]["stderr"]["prefix"])
        self.assertEqual(0, receipt["ui_hierarchy_dumps"]["completed"])

    def test_incomplete_or_differently_scoped_receipts_fail(self):
        receipt = {"source_commit": "a" * 40, "scope": "owned-installed-aosp-emulator", "status": "passed",
                   "unsigned_apk_unchanged": True,
                   "emulation": {"mode": "software", "accel_argument": "off", "boot_timeout_seconds": 900,
                                 "unsupported_software_opt_in": True},
                   "guest_readiness": {"ready": True, "ui_dump_path": smoke.UI_DUMP_PATH,
                                       "last_checks": ready_checks(), "interactive": ready_interactive()},
                   "cases": complete_installed_cases()}
        smoke.complete_receipt(receipt, "a" * 40)
        invalid = []
        for key, value in (("source_commit", "b" * 40), ("scope", "simulated"),
                           ("status", "failed"), ("unsigned_apk_unchanged", False),
                           ("guest_readiness", None), ("guest_readiness", {"ready": True}),
                           ("guest_readiness", {"ready": False, "ui_dump_path": smoke.UI_DUMP_PATH, "last_checks": ready_checks()}),
                           ("guest_readiness", {"ready": True, "last_checks": ready_checks()}),
                           ("guest_readiness", {"ready": True, "ui_dump_path": "/sdcard/pyai-smoke-window.xml", "last_checks": ready_checks()})):
            changed = copy.deepcopy(receipt)
            changed[key] = value
            invalid.append(changed)
        missing, duplicate, skipped = [copy.deepcopy(receipt) for _ in range(3)]
        missing["cases"].pop()
        duplicate["cases"][1] = duplicate["cases"][0]
        skipped["cases"][2]["status"] = "not_run"
        changed = copy.deepcopy(receipt)
        changed["guest_readiness"]["last_checks"]["user_state"]["stdout_tail"] = "RUNNING_LOCKED"
        invalid.append(changed)
        for changed in invalid + [missing, duplicate, skipped]:
            with self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(changed, "a" * 40)

    def test_setup_failure_report_never_counts_unexecuted_cases_as_passed(self):
        receipt = {"status": "failed", "error": "No KVM", "cases":
                   [{"id": name, "status": "not_run"} for name in smoke.CASE_IDS]}
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            smoke.write_reports(output, receipt)
            suite = ET.parse(output / "junit.xml").getroot()
            self.assertEqual("1", suite.get("failures"))
            self.assertEqual("5", suite.get("skipped"))
            self.assertEqual(5, len(suite.findall("testcase/skipped")))
            self.assertEqual("No KVM", suite.find("testcase/failure").text)


def startup_display_fixture(profile="raster-720x1280-280"):
    """Independent synthetic receipt, usable against the pre-experiment validator."""
    avd_name = "pyai_smoke_" + "a" * 32
    baseline = {"hw.lcd.width": "1080", "hw.lcd.height": "1920", "hw.lcd.density": "420"}
    selected = baseline if profile == "pixel-2" else {
        "hw.lcd.width": "720", "hw.lcd.height": "1280", "hw.lcd.density": "280"}
    other = b"hw.cpu.ncore=2\nhw.ramSize=2048\n"

    def configuration(properties):
        raw = other + "".join(key + "=" + value + "\n" for key, value in properties.items()).encode()
        return {"sha256": hashlib.sha256(raw).hexdigest(), "bytes": len(raw), "properties": dict(properties),
                "other_lines_sha256": hashlib.sha256(other).hexdigest()}

    def observation(name, text):
        return {"arguments": ["shell", "wm", name], "exit_code": 0, "timeout_seconds": 30, "seconds": 0,
                "stdout_retained_character_limit": 1024, "stdout_tail_truncated": False, "stdout_tail": text,
                "stdout": smoke.ui_stream_observation(text), "stderr": smoke.ui_stream_observation("")}

    return {"profile": profile, "avd_name": avd_name, "scope": "owned-avd-before-emulator-start",
            "verified": True, "configuration_before": configuration(baseline),
            "configuration_after": configuration(selected), "emulator_hardware": configuration(selected),
            "changed_keys": sorted(selected) if profile != "pixel-2" else [],
            "observations": {
                "size": observation("size", "Physical size: " + selected["hw.lcd.width"] + "x" + selected["hw.lcd.height"] + "\n"),
                "density": observation("density", "Physical density: " + selected["hw.lcd.density"] + "\n")}}


def complete_startup_display_fixture():
    display = startup_display_fixture()
    return {"source_commit": "a" * 40, "scope": "owned-installed-aosp-emulator", "status": "passed",
            "avd_name": display["avd_name"], "startup_display": display,
            "unsigned_apk_unchanged": True, "unsigned_apk_sha256": "b" * 64, "expected_unsigned_apk_sha256": "b" * 64,
            "emulation": {"mode": "hvf", "accel_argument": "on", "boot_timeout_seconds": 600,
                          "unsupported_software_opt_in": False,
                          "host": dict(smoke.HVF_HOST_IDENTITY, kern_hv_support="1", support_check={
                              "exit_code": 0, "stdout": "1\n", "stderr": "", "output_truncated": False})},
            "host_acceleration": {"exit_code": 0, "stderr": "", "output_truncated": False,
                                  "stdout": "accel:\n0\nHypervisor.Framework OS X Version 15.7\naccel\n"},
            "guest_readiness": {"ready": True, "ui_dump_path": smoke.UI_DUMP_PATH,
                                "last_checks": ready_checks(), "interactive": ready_interactive()},
            "cases": complete_installed_cases()}


class StartupDisplayGuardTest(unittest.TestCase):
    def test_raster_selection_is_explicit_and_has_no_host_side_effect(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(smoke, "command") as command:
            for mode in ("kvm", "hvf", "software"):
                self.assertEqual("pixel-2", smoke.display_profile_setting(mode))
            with patch.dict(os.environ, {"PYAI_EMULATOR_DISPLAY_PROFILE": "raster-720x1280-280"}):
                for mode in ("hvf", "kvm"):
                    self.assertEqual("raster-720x1280-280", smoke.display_profile_setting(mode))
                for mode in ("software", "automatic", "HVF", ""):
                    with self.assertRaises(smoke.SmokeFailure):
                        smoke.display_profile_setting(mode)
            for value in ("", "automatic", "1080x1920", "raster-720x1280-280 "):
                with patch.dict(os.environ, {"PYAI_EMULATOR_DISPLAY_PROFILE": value}), self.assertRaises(smoke.SmokeFailure):
                    smoke.display_profile_setting("hvf")
            command.assert_not_called()

    def make_avd(self, root, raw=None):
        avd_name = "pyai_smoke_" + "a" * 32
        directory = root / (avd_name + ".avd")
        directory.mkdir()
        raw = raw if raw is not None else (b"AvdId=synthetic\nhw.cpu.ncore=2\nhw.ramSize=2048\n"
                                           b"hw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\n"
                                           b"image.sysdir.1=system-images/android-35/default/x86_64/\n")
        (directory / "config.ini").write_bytes(raw)
        return avd_name, directory

    def test_startup_edit_changes_only_the_three_display_values_and_default_is_byte_exact(self):
        for profile in ("pixel-2", "raster-720x1280-280"):
            for newline in (b"\n", b"\r\n"):
                with self.subTest(profile=profile, newline=newline), tempfile.TemporaryDirectory() as temporary:
                    root, receipt = Path(temporary), {}
                    original = (b"hw.cpu.ncore=2\nhw.lcd.width = 1080\nhw.lcd.height=1920\n"
                                b"hw.lcd.density=420\nhw.ramSize=2048\n").replace(b"\n", newline)
                    avd_name, directory = self.make_avd(root, original)
                    with patch.object(smoke.subprocess, "Popen") as process, patch.object(smoke, "command") as command:
                        smoke.configure_startup_display(root, avd_name, profile, receipt)
                    expected = original if profile == "pixel-2" else original.replace(
                        b"width = 1080", b"width =720").replace(b"height=1920", b"height=1280").replace(b"density=420", b"density=280")
                    self.assertEqual(expected, (directory / "config.ini").read_bytes())
                    state = receipt["startup_display"]
                    self.assertFalse(state["verified"])
                    self.assertEqual(hashlib.sha256(original).hexdigest(), state["configuration_before"]["sha256"])
                    self.assertEqual(hashlib.sha256(expected).hexdigest(), state["configuration_after"]["sha256"])
                    self.assertEqual(state["configuration_before"]["other_lines_sha256"], state["configuration_after"]["other_lines_sha256"])
                    self.assertEqual(sorted(smoke.DISPLAY_CONFIGS[profile]) if profile != "pixel-2" else [], state["changed_keys"])
                    process.assert_not_called()
                    command.assert_not_called()

    def test_startup_edit_rejects_incomplete_duplicate_changed_or_unreadable_defaults_without_writing(self):
        baseline = b"hw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\n"
        invalid = [baseline.replace(b"1080", b"720"), baseline.replace(b"420", b"280"),
                   baseline.replace(b"hw.lcd.height=1920\n", b""), baseline + b"hw.lcd.width=1080\n",
                   baseline.replace(b"420", b"+420"), baseline.replace(b"420", b"420 # comment"),
                   baseline + b"\xff", b"", baseline + b"#" * 65536]
        for raw in invalid:
            with self.subTest(raw_bytes=len(raw)), tempfile.TemporaryDirectory() as temporary:
                root, receipt = Path(temporary), {}
                avd_name, directory = self.make_avd(root, raw)
                with self.assertRaises((smoke.SmokeFailure, UnicodeError)):
                    smoke.configure_startup_display(root, avd_name, "raster-720x1280-280", receipt)
                self.assertEqual(raw, (directory / "config.ini").read_bytes())
                self.assertFalse(receipt["startup_display"]["verified"])
                self.assertIn("error", receipt["startup_display"])

    def test_startup_edit_refuses_foreign_names_links_and_shared_files(self):
        for link_kind in ("file", "dangling", "directory", "root", "hardlink", "foreign-name"):
            with self.subTest(link_kind=link_kind), tempfile.TemporaryDirectory() as temporary:
                container = Path(temporary)
                root = container / "owned"
                root.mkdir()
                avd_name, directory = self.make_avd(root)
                original = (directory / "config.ini").read_bytes()
                sentinel = container / "unrelated.ini"
                sentinel.write_bytes(original)
                if link_kind in ("file", "dangling", "hardlink"):
                    (directory / "config.ini").unlink()
                    if link_kind == "hardlink":
                        os.link(sentinel, directory / "config.ini")
                    else:
                        (directory / "config.ini").symlink_to(sentinel if link_kind == "file" else container / "absent")
                elif link_kind == "directory":
                    moved = container / "unrelated-avd"
                    directory.rename(moved)
                    directory.symlink_to(moved, target_is_directory=True)
                elif link_kind == "root":
                    alias = container / "alias"
                    alias.symlink_to(root, target_is_directory=True)
                    root = alias
                else:
                    avd_name = "../unrelated"
                with self.assertRaises(smoke.SmokeFailure):
                    smoke.configure_startup_display(root, avd_name, "raster-720x1280-280", {})
                self.assertEqual(original, sentinel.read_bytes())

    def test_startup_edit_requires_actual_file_readback_before_launch(self):
        with tempfile.TemporaryDirectory() as temporary:
            root, receipt = Path(temporary), {}
            avd_name, directory = self.make_avd(root)
            original = (directory / "config.ini").read_bytes()
            with patch.object(Path, "write_bytes", return_value=len(original)), self.assertRaisesRegex(smoke.SmokeFailure, "readback differs"):
                smoke.configure_startup_display(root, avd_name, "raster-720x1280-280", receipt)
            self.assertEqual(original, (directory / "config.ini").read_bytes())
            self.assertFalse(receipt["startup_display"]["verified"])

    def prepare_observation(self, root, profile="raster-720x1280-280"):
        receipt = {}
        avd_name, directory = self.make_avd(root)
        smoke.configure_startup_display(root, avd_name, profile, receipt)
        (directory / "hardware-qemu.ini").write_bytes((directory / "config.ini").read_bytes())
        device = Mock(spec=smoke.Device)
        device.avd_name = avd_name
        selected = startup_display_fixture(profile)["observations"]
        device.adb.side_effect = [subprocess.CompletedProcess([], 0, selected[name]["stdout_tail"], "")
                                  for name in ("size", "density")]
        return receipt, directory, device

    def test_observed_physical_display_binds_generated_hardware_and_same_logical_phone_geometry(self):
        for profile in ("pixel-2", "raster-720x1280-280"):
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                receipt, directory, device = self.prepare_observation(root, profile)
                smoke.observe_startup_display(device, root, receipt)
                state = receipt["startup_display"]
                self.assertTrue(smoke.startup_display_passes(state, profile))
                self.assertEqual(hashlib.sha256((directory / "hardware-qemu.ini").read_bytes()).hexdigest(), state["emulator_hardware"]["sha256"])
                self.assertEqual([call("shell", "wm", "size", timeout=30, check=False),
                                  call("shell", "wm", "density", timeout=30, check=False)], device.adb.call_args_list)
                device.verify_identity.assert_called_once_with()
                device.shell.assert_not_called()
                device.launch.assert_not_called()
        self.assertEqual(720 * 420, 1080 * 280)
        self.assertEqual(1280 * 420, 1920 * 280)
        self.assertEqual(720 * 1280 * 9, 1080 * 1920 * 4)

    def test_display_observation_rejects_overrides_stale_hardware_errors_and_stream_noise(self):
        invalid = [("size", 0, "Physical size: 1080x1920\n", ""),
                   ("size", 0, "Physical size: 1080x1920\nOverride size: 720x1280\n", ""),
                   ("size", 0, "Physical size: 1280x720\n", ""),
                   ("density", 0, "Physical density: 420\nOverride density: 280\n", ""),
                   ("density", 0, "Physical density: 280\n\n", ""),
                   ("density", 1, "Physical density: 280\n", ""),
                   ("density", 0, "Physical density: 280\n", "service error"),
                   ("size", 0, "x" * 2048, "")]
        for name, code, stdout, stderr in invalid:
            with self.subTest(name=name, code=code, stdout=stdout[:80]), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                receipt, directory, device = self.prepare_observation(root)
                answers = [subprocess.CompletedProcess([], 0, "Physical size: 720x1280\n", ""),
                           subprocess.CompletedProcess([], 0, "Physical density: 280\n", "")]
                answers[0 if name == "size" else 1] = subprocess.CompletedProcess([], code, stdout, stderr)
                device.adb.side_effect = answers
                with self.assertRaises(smoke.SmokeFailure):
                    smoke.observe_startup_display(device, root, receipt)
                self.assertFalse(receipt["startup_display"]["verified"])
                self.assertIn("error", receipt["startup_display"])
                self.assertEqual(code, receipt["startup_display"]["observations"][name]["exit_code"])
                device.launch.assert_not_called()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            receipt, directory, device = self.prepare_observation(root)
            (directory / "hardware-qemu.ini").write_bytes(b"hw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\n")
            with self.assertRaises(smoke.SmokeFailure):
                smoke.observe_startup_display(device, root, receipt)
            self.assertFalse(receipt["startup_display"]["verified"])

    def test_display_timeout_foreign_avd_or_missing_generated_hardware_cannot_become_verified(self):
        for reason in ("timeout", "process", "foreign", "hardware-missing", "hardware-symlink"):
            with self.subTest(reason=reason), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                receipt, directory, device = self.prepare_observation(root)
                if reason == "timeout":
                    error = subprocess.TimeoutExpired("adb", 30, output=b"Physical size: 720", stderr=b"partial")
                    device.adb.side_effect = error
                elif reason == "process":
                    error = smoke.SmokeFailure("Owned emulator process exited")
                    device.adb.side_effect = error
                elif reason == "foreign":
                    device.avd_name = "pyai_smoke_" + "b" * 32
                else:
                    (directory / "hardware-qemu.ini").unlink()
                    if reason == "hardware-symlink":
                        (directory / "hardware-qemu.ini").symlink_to(directory / "config.ini")
                with self.assertRaises((smoke.SmokeFailure, OSError, subprocess.TimeoutExpired)):
                    smoke.observe_startup_display(device, root, receipt)
                self.assertFalse(receipt["startup_display"]["verified"])
                self.assertIn("error", receipt["startup_display"])
                self.assertLessEqual(device.adb.call_count, 1)
                if reason == "timeout":
                    observed = receipt["startup_display"]["observations"]["size"]
                    self.assertEqual(30, observed["command_timeout_seconds"])
                    self.assertEqual("Physical size: 720", observed["stdout"]["prefix"])
                    self.assertEqual("partial", observed["stderr"]["prefix"])
                device.launch.assert_not_called()

    def test_final_receipt_rejects_unbound_startup_configuration_and_observation_claims(self):
        receipt = complete_startup_display_fixture()
        smoke.complete_receipt(receipt, "a" * 40, expected_mode="hvf")
        invalid = []
        for key, value in (("verified", False), ("scope", "postboot-wm-override"), ("error", "failed"),
                           ("changed_keys", ["hw.cpu.ncore"]), ("avd_name", "pyai_smoke_" + "b" * 32)):
            changed = copy.deepcopy(receipt)
            changed["startup_display"][key] = value
            invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["startup_display"]["emulator_hardware"]["properties"]["hw.lcd.width"] = "1080"
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["startup_display"]["configuration_after"]["other_lines_sha256"] = "c" * 64
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        size = changed["startup_display"]["observations"]["size"]
        size["stdout_tail"] = "Physical size: 1080x1920\n"
        size["stdout"] = smoke.ui_stream_observation(size["stdout_tail"])
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["startup_display"]["observations"]["density"]["stderr"]["prefix"] = "contradiction"
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["startup_display"]["observations"]["size"]["stdout"]["text_sha256"] = "d" * 64
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["startup_display"]["observations"]["size"]["command_timeout_seconds"] = 30
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["startup_display"].pop("emulator_hardware")
        invalid.append(changed)
        for index, changed in enumerate(invalid):
            with self.subTest(case=index), self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(changed, "a" * 40, expected_mode="hvf")

    def test_selected_experiment_requires_its_exact_receipt_and_all_original_gates(self):
        receipt = complete_startup_display_fixture()
        smoke.complete_receipt(receipt, "a" * 40, expected_mode="hvf", expected_display_profile="raster-720x1280-280")
        for profile in ("pixel-2", "unknown"):
            with self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(receipt, "a" * 40, expected_display_profile=profile)
        absent = copy.deepcopy(receipt)
        absent.pop("startup_display")
        with self.assertRaises(smoke.SmokeFailure):
            smoke.complete_receipt(absent, "a" * 40, expected_display_profile="raster-720x1280-280")
        invalid = []
        for key, value in (("status", "failed"), ("unsigned_apk_unchanged", False),
                           ("host_acceleration", {}), ("expected_unsigned_apk_sha256", "c" * 64)):
            changed = copy.deepcopy(receipt)
            changed[key] = value
            invalid.append(changed)
        for case in range(5):
            changed = copy.deepcopy(receipt)
            changed["cases"][case]["status"] = "not_run"
            invalid.append(changed)
        for name, _, _ in smoke.GUEST_READINESS_COMMANDS:
            changed = copy.deepcopy(receipt)
            changed["guest_readiness"]["last_checks"][name]["exit_code"] = 1
            invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["guest_readiness"]["interactive"]["ready"] = False
        invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["emulation"]["mode"] = "kvm"
        changed["emulation"]["boot_timeout_seconds"] = 300
        invalid.append(changed)
        for changed in invalid:
            with self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(changed, "a" * 40, expected_display_profile="raster-720x1280-280")

    def test_kvm_raster_requires_its_own_hardware_profile_and_all_installed_results(self):
        receipt = complete_startup_display_fixture()
        receipt["emulation"] = {"mode": "kvm", "accel_argument": "on", "boot_timeout_seconds": 300,
                                "unsupported_software_opt_in": False}
        receipt["host_acceleration"] = {"exit_code": 0, "stderr": "", "output_truncated": False,
                                        "stdout": "accel:\n0\nKVM (version 12) is installed and usable.\naccel\n"}
        receipt["emulator_version"] = "Android emulator version 37.1.11.0 (build_id 15917651) (CL:N/A)"
        smoke.complete_receipt(receipt, "a" * 40, expected_mode="kvm",
                               expected_display_profile="raster-720x1280-280")
        invalid = []
        for key in ("startup_display", "host_acceleration", "emulator_version", "guest_readiness", "cases"):
            changed = copy.deepcopy(receipt)
            changed.pop(key)
            invalid.append(changed)
        for profile in ("pixel-2", "unknown"):
            changed = copy.deepcopy(receipt)
            changed["startup_display"] = startup_display_fixture(profile) if profile == "pixel-2" else {}
            invalid.append(changed)
        changed = copy.deepcopy(receipt)
        changed["emulation"]["boot_timeout_seconds"] = 600
        invalid.append(changed)
        for case in range(5):
            changed = copy.deepcopy(receipt)
            changed["cases"][case]["status"] = "not_run"
            invalid.append(changed)
        for changed in invalid:
            with self.assertRaises(smoke.SmokeFailure):
                smoke.complete_receipt(changed, "a" * 40, expected_mode="kvm",
                                       expected_display_profile="raster-720x1280-280")



def data_source_case_fixture():
    """Independent synthetic observations; these fixtures are not installed-device evidence."""
    draft_id = "draft-11111111-2222-4333-8444-555555555555"
    selection_id = "selection_" + "a" * 32
    selection_label = "data_source \u00b7 primary \u00b7 " + selection_id
    data = {
        "scope": "installed-visible-controls-not-raw-storage",
        "catalog_choice": "data_source \u00b7 cat.data_source.fixture @ 2026.10-demo",
        "draft_id": draft_id, "selection_id": selection_id, "selection_label": selection_label,
        "add_acknowledgment": {
            "text": "Local selection revision saved. Compatibility, cost and readiness remain unestablished.",
            "form_retired": True, "draft_id": draft_id},
        "configure_acknowledgment": {
            "text": "Local selection revision saved. Compatibility, cost and readiness remain unestablished.",
            "form_retired": True, "draft_id": draft_id},
        "reload_acknowledgment": {"text": "Saved locally.", "draft_id": draft_id},
    }
    for phase, prefix, supplied in (
            ("initial", "09-data-source-initial", False),
            ("configured", "10-data-source-configured", True),
            ("reopened", "11-data-source-reopened", True)):
        frames = {}
        for field in ("connector", "minutes", "enabled"):
            xml = ('<hierarchy phase="' + phase + '" field="' + field + '" />').encode()
            frames[field] = {"path": prefix + "-" + field + ".xml", "bytes": len(xml),
                             "sha256": hashlib.sha256(xml).hexdigest()}
        data[phase] = {
            "draft_id": draft_id, "selection_id": selection_id, "selection_label": selection_label,
            "connector_supplied": False, "connector_editor_enabled": False,
            "connector_text": "Optional; supply explicitly",
            "refresh_supplied": supplied, "refresh_editor_enabled": supplied,
            "refresh_text": "60" if supplied else "Optional; supply explicitly",
            "refresh_minutes": 60 if supplied else None, "enabled": True if supplied else None,
            "selection_enabled": False, "frames": frames}
    return {
        "id": "typed_data_source_acknowledged_save_survives_force_stop", "status": "passed",
        "data_source": data,
        "process_restart": {"terminated_pid": "123", "relaunch_pid": "456", "method": "am force-stop"}}


def complete_installed_cases():
    return [
        {"id": "installed_synthetic_launch", "status": "passed"},
        {"id": "acknowledged_save_survives_force_stop", "status": "passed"},
        {"id": "pending_fields_survive_rotation", "status": "passed"},
        {"id": "confirmed_deletion_does_not_resurrect", "status": "passed"},
        data_source_case_fixture(),
    ]


def data_source_optional_fixture(label="Refresh interval (minutes)", *, supplied=False, value=None):
    """Synthetic accessibility nodes from the native editor's literal control order."""
    root = ET.Element("hierarchy")
    parent = ET.SubElement(root, "node")
    label_node = node(label)
    supply = node("Supply " + label, "android.widget.CheckBox")
    supply.set("checkable", "true")
    supply.set("checked", "true" if supplied else "false")
    editor = node("Optional; supply explicitly" if value is None else value, "android.widget.EditText")
    editor.set("enabled", "true" if supplied else "false")
    parent.extend([label_node, supply, editor, node("Optional field rule")])
    return root, parent, label_node, supply, editor


def data_source_boolean_fixture():
    root = ET.Element("hierarchy")
    root.append(node("Data-source setting: enabled"))
    listing = node(kind="android.widget.ListView")
    root.append(listing)
    choices = []
    for label in ("Not supplied", "False", "True"):
        choice = node(label, "android.widget.CheckedTextView")
        choice.set("checkable", "true")
        choice.set("checked", "true" if label == "Not supplied" else "false")
        listing.append(choice)
        choices.append(choice)
    return root, listing, choices


def data_source_list_fixture(title="Saved components", label=None):
    root = ET.Element("hierarchy")
    header = node(title)
    listing = node(kind="android.widget.ListView")
    row = node(label if label is not None else "data_source \u00b7 primary \u00b7 selection_" + "a" * 32)
    listing.append(row)
    root.extend([header, listing])
    return root, header, listing, row


def data_source_form_fixture(*, configured=False, selection_label=None):
    label = selection_label or "data_source \u00b7 primary \u00b7 selection_" + "a" * 32
    root = ET.Element("hierarchy")
    root.append(node(label, box="[0,0][400,40]"))
    viewport = node(kind="android.widget.ScrollView", box="[0,40][400,460]")
    root.append(viewport)
    for index, field in enumerate(("Connector secret reference", "Refresh interval (minutes)")):
        supplied = configured and index == 1
        _, parent, title, supply, editor = data_source_optional_fixture(
            field, supplied=supplied, value="60" if supplied else None)
        start = 50 + index * 110
        title.set("bounds", "[10," + str(start) + "][390," + str(start + 20) + "]")
        supply.set("bounds", "[10," + str(start + 20) + "][390," + str(start + 45) + "]")
        editor.set("bounds", "[10," + str(start + 45) + "][390," + str(start + 80) + "]")
        viewport.append(parent)
    viewport.append(node("Data-source setting: enabled", box="[10,280][390,310]"))
    viewport.append(node("True" if configured else "Not supplied", "android.widget.Button",
                         box="[10,310][390,350]"))
    root.append(node("Commit local revision", "android.widget.Button", box="[0,460][400,500]"))
    return root, viewport


def data_source_lower_edge_fixture():
    """Synthetic fixed-text shape of the retained failed frame, not device execution."""
    title = "data_source \u00b7 primary \u00b7 selection_" + "a" * 32
    root = ET.Element("hierarchy", rotation="0")
    heading = node(title, box="[88,102][631,183]")
    heading.set("resource-id", "android:id/alertTitle")
    viewport = node(kind="android.widget.ScrollView", box="[46,183][673,1059]", scrollable="true")
    layout = node(kind="android.widget.LinearLayout", box="[46,183][673,1059]")
    row = node(kind="android.widget.LinearLayout", box="[46,899][673,1059]")
    label = node("Connector secret reference", box="[46,1020][673,1054]")
    supply = node("Supply Connector secret reference", "android.widget.CheckBox", box="[46,1054][673,1059]")
    supply.attrib.update(checkable="true", checked="false")
    row.extend([label, supply])
    layout.append(row)
    viewport.append(layout)
    panel = node(kind="android.widget.ScrollView", box="[46,1066][673,1161]", scrollable="false")
    panel.set("resource-id", "android:id/buttonPanel")
    commit = node("COMMIT LOCAL REVISION", "android.widget.Button", box="[312,1066][652,1161]")
    commit.set("resource-id", "android:id/button1")
    panel.append(commit)
    root.extend([heading, viewport, panel])
    return root, viewport, row, label, supply, commit


class DataSourceInstalledGuardTest(unittest.TestCase):
    def test_data_source_observed_uppercase_commit_identifies_the_current_form(self):
        root, _, _, _, _, commit = data_source_lower_edge_fixture()
        title = root[0].get("text")
        self.assertTrue(smoke.data_source_form_present(root, title))
        for text in ("Commit local revision", "COMMIT LOCAL REVISION"):
            commit.set("text", text)
            self.assertTrue(smoke.data_source_form_present(root, title))
        for text in ("commit local revision", "Commit Local Revision", "COMMIT LOCAL REVISION ",
                     "COMMIT LOCAL REVISION\n", "COMMIT LOCAL REVISION now"):
            commit.set("text", text)
            with self.subTest(text=text):
                self.assertFalse(smoke.data_source_form_present(root, title))

    def test_data_source_uppercase_commit_keeps_uniqueness_and_owned_control_requirements(self):
        for alteration in ("duplicate_uppercase", "duplicate_mixedcase", "foreign", "wrong_class", "wrong_id",
                           "hidden", "wrong_title", "duplicate_title"):
            root, _, _, _, _, commit = data_source_lower_edge_fixture()
            title = root[0].get("text")
            if alteration.startswith("duplicate_") and alteration != "duplicate_title":
                duplicate = copy.deepcopy(commit)
                if alteration == "duplicate_mixedcase":
                    duplicate.set("text", "Commit local revision")
                root.append(duplicate)
            elif alteration == "foreign":
                commit.set("package", "another.application")
            elif alteration == "wrong_class":
                commit.set("class", smoke.TEXT_VIEW)
            elif alteration == "wrong_id":
                commit.set("resource-id", "android:id/button2")
            elif alteration == "hidden":
                commit.set("bounds", "[0,0][0,0]")
            elif alteration == "wrong_title":
                root[0].set("text", title + "other")
            else:
                root.append(copy.deepcopy(root[0]))
            with self.subTest(alteration=alteration):
                if alteration.startswith("duplicate_"):
                    with self.assertRaisesRegex(smoke.SmokeFailure, "Ambiguous"):
                        smoke.data_source_form_present(root, title)
                else:
                    self.assertFalse(smoke.data_source_form_present(root, title))

    def test_data_source_uppercase_commit_must_retire_before_acknowledgment(self):
        title = "data_source \u00b7 primary \u00b7 selection_" + "a" * 32
        for enabled in ("true", "false"):
            root = ET.Element("hierarchy")
            acknowledgment = node(smoke.COMPONENT_ACKNOWLEDGMENT)
            commit = node("COMMIT LOCAL REVISION", smoke.BUTTON)
            commit.set("enabled", enabled)
            root.extend([acknowledgment, commit])
            with self.subTest(enabled=enabled):
                self.assertIsNone(smoke.data_source_commit_ack(root, title))
                root.remove(commit)
                root.append(node(title))
                self.assertIsNone(smoke.data_source_commit_ack(root, title))
                root.remove(root[-1])
                self.assertIs(acknowledgment, smoke.data_source_commit_ack(root, title))

    def test_data_source_observed_lower_edge_supply_prefix_waits_for_complete_controls(self):
        root, _, _, _, _, _ = data_source_lower_edge_fixture()
        self.assertIsNone(smoke.data_source_optional_controls(root, smoke.DATA_SOURCE_REFERENCE_LABEL))

    def test_data_source_lower_edge_deferral_requires_the_exact_owned_clipped_prefix(self):
        for alteration in ("no_editor_inside_viewport", "supply_above_edge", "supply_tall", "label_gap",
                           "wrong_supply", "wrong_class", "foreign", "not_checkable", "disabled",
                           "checked", "missing_checked", "label_only", "interposed", "duplicate_supply",
                           "duplicate_label", "disabled_viewport", "no_viewport", "duplicate_viewport",
                           "button_panel_viewport", "outside_viewport", "overlapping_sibling"):
            root, viewport, row, label, supply, _ = data_source_lower_edge_fixture()
            if alteration == "no_editor_inside_viewport":
                viewport.set("bounds", "[46,183][673,1200]")
            elif alteration == "supply_above_edge":
                supply.set("bounds", "[46,1054][673,1058]")
            elif alteration == "supply_tall":
                label.set("bounds", "[46,990][673,1020]")
                supply.set("bounds", "[46,1020][673,1059]")
            elif alteration == "label_gap":
                label.set("bounds", "[46,1020][673,1050]")
            elif alteration == "wrong_supply":
                supply.set("text", "Supply Refresh interval (minutes)")
            elif alteration == "wrong_class":
                supply.set("class", smoke.TEXT_VIEW)
            elif alteration == "foreign":
                supply.set("package", "another.application")
            elif alteration == "not_checkable":
                supply.set("checkable", "false")
            elif alteration == "disabled":
                supply.set("enabled", "false")
            elif alteration == "checked":
                supply.set("checked", "true")
            elif alteration == "missing_checked":
                del supply.attrib["checked"]
            elif alteration == "label_only":
                row.remove(supply)
            elif alteration == "interposed":
                row.insert(1, node("Unrelated control"))
            elif alteration == "duplicate_supply":
                root.append(copy.deepcopy(supply))
            elif alteration == "duplicate_label":
                root.append(copy.deepcopy(label))
            elif alteration == "disabled_viewport":
                viewport.set("enabled", "false")
            elif alteration == "no_viewport":
                viewport.set("class", "android.widget.LinearLayout")
            elif alteration == "duplicate_viewport":
                root.append(node(kind="android.widget.ScrollView", box="[46,183][673,1059]"))
            elif alteration == "button_panel_viewport":
                viewport.set("resource-id", "android:id/buttonPanel")
            elif alteration == "outside_viewport":
                viewport[0].remove(row)
                root.append(row)
            else:
                viewport[0].remove(row)
                root[-1].append(row)  # Matching coordinates do not establish descendant ownership.
            with self.subTest(alteration=alteration), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_optional_controls(root, smoke.DATA_SOURCE_REFERENCE_LABEL)

    def test_data_source_lower_edge_observation_requires_a_fresh_complete_frame(self):
        prefix, _, _, _, _, _ = data_source_lower_edge_fixture()
        title = prefix[0].get("text")
        complete, _ = data_source_form_fixture(selection_label=title)
        complete[-1].set("text", "COMMIT LOCAL REVISION")
        complete[-1].set("resource-id", "android:id/button1")
        identity = {"draft_id": "draft-" + "a" * 8 + "-" + "a" * 4 + "-" + "a" * 4 + "-" + "a" * 4 + "-" + "a" * 12,
                    "selection_id": "selection_" + "a" * 32, "selection_label": title,
                    "selection_enabled": False}
        with tempfile.TemporaryDirectory() as temporary:
            ui = smoke.Ui(Mock(spec=smoke.Device), Path(temporary), {})
            ui.snapshot = Mock(side_effect=[prefix, complete])
            ui.scroll = Mock(return_value=True)
            observed = smoke.observe_data_source(ui, identity, "initial")
            self.assertFalse(observed["connector_supplied"])
            self.assertFalse(observed["refresh_supplied"])
            self.assertIsNone(observed["enabled"])
            self.assertEqual(2, ui.observations["data_source_observations"]["initial"]["snapshots"])
            self.assertEqual(1, ui.scroll.call_count)
            for frame in observed["frames"].values():
                self.assertEqual(ET.tostring(complete, encoding="utf-8", xml_declaration=True),
                                 (Path(temporary) / frame["path"]).read_bytes())

    def test_data_source_persistent_clipped_prefix_never_produces_observed_values_or_frames(self):
        root, _, _, _, _, _ = data_source_lower_edge_fixture()
        with tempfile.TemporaryDirectory() as temporary:
            ui = smoke.Ui(Mock(spec=smoke.Device), Path(temporary), {})
            ui.snapshot = Mock(return_value=root)
            ui.scroll = Mock(return_value=True)
            with self.assertRaisesRegex(smoke.SmokeFailure, "did not observe all three exact controls"):
                smoke.observe_data_source(ui, {"selection_label": root[0].get("text")}, "initial")
            self.assertEqual([], list(Path(temporary).iterdir()))
            trace = ui.observations["data_source_observations"]["initial"]
            self.assertEqual([], trace["observed_fields"])
            self.assertEqual("searching", trace["status"])
            self.assertEqual(1, ui.scroll.call_count)

    def test_fifth_case_keeps_all_four_original_case_identities_and_order(self):
        self.assertEqual((
            "installed_synthetic_launch",
            "acknowledged_save_survives_force_stop",
            "pending_fields_survive_rotation",
            "confirmed_deletion_does_not_resurrect",
            "typed_data_source_acknowledged_save_survives_force_stop",
        ), smoke.CASE_IDS)
        self.assertEqual(list(smoke.CASE_IDS), [row["id"] for row in complete_installed_cases()])

    def test_data_source_optional_controls_bind_both_literal_supply_rows(self):
        for label in ("Connector secret reference", "Refresh interval (minutes)"):
            for supplied, value in ((False, None), (True, None), (True, "60")):
                root, _, _, supply, editor = data_source_optional_fixture(
                    label, supplied=supplied, value=value)
                with self.subTest(label=label, supplied=supplied, value=value):
                    observed = smoke.data_source_optional_controls(root, label)
                    self.assertIs(supply, observed[0])
                    self.assertIs(editor, observed[1])
        with self.assertRaises(smoke.SmokeFailure):
            smoke.data_source_optional_controls(ET.Element("hierarchy"), "Another field")

    def test_data_source_optional_controls_reject_reordered_missing_and_duplicate_rows(self):
        for alteration in ("interposed", "reversed", "missing_editor", "wrong_supply", "duplicate_label"):
            root, parent, label, supply, editor = data_source_optional_fixture()
            if alteration == "interposed":
                parent.insert(1, node("Unrelated control"))
            elif alteration == "reversed":
                parent.remove(editor)
                parent.insert(1, editor)
            elif alteration == "missing_editor":
                parent.remove(editor)
            elif alteration == "wrong_supply":
                supply.set("text", "Supply Connector secret reference")
            else:
                parent.append(copy.deepcopy(label))
            with self.subTest(alteration=alteration), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_optional_controls(root, "Refresh interval (minutes)")

    def test_data_source_optional_controls_reject_inconsistent_or_unwitnessed_authority(self):
        for target, field, value in (
                ("supply", "enabled", "false"), ("supply", "checkable", "false"),
                ("supply", "checkable", ""), ("supply", "checked", "False"),
                ("supply", "checked", ""), ("editor", "enabled", "true"),
                ("editor", "enabled", ""), ("editor", "text", ""),
                ("editor", "text", "Optional; supply explicitly."),
                ("editor", "text", "60")):
            root, _, _, supply, editor = data_source_optional_fixture()
            (supply if target == "supply" else editor).set(field, value)
            with self.subTest(target=target, field=field, value=value), \
                    self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_optional_controls(root, "Refresh interval (minutes)")
        root, _, _, _, editor = data_source_optional_fixture(supplied=True, value="60")
        editor.set("enabled", "false")
        with self.assertRaises(smoke.SmokeFailure):
            smoke.data_source_optional_controls(root, "Refresh interval (minutes)")

    def test_data_source_optional_controls_cannot_use_foreign_or_invisible_nodes(self):
        for target in ("label", "supply", "editor"):
            for field, value in (("package", "another.application"), ("bounds", "[0,0][0,0]")):
                root, _, label, supply, editor = data_source_optional_fixture()
                {"label": label, "supply": supply, "editor": editor}[target].set(field, value)
                with self.subTest(target=target, field=field):
                    self.assertIsNone(smoke.data_source_optional_controls(root, "Refresh interval (minutes)"))

    def test_data_source_enabled_field_requires_its_current_adjacent_button(self):
        for text in ("Not supplied", "False", "True"):
            root = ET.Element("hierarchy")
            label, button = node("Data-source setting: enabled"), node(text, "android.widget.Button")
            root.extend([label, button])
            self.assertIs(button, smoke.data_source_enabled_control(root))
        for field, value in (("enabled", "false"), ("text", "true"), ("class", "android.widget.TextView")):
            root = ET.Element("hierarchy")
            label, button = node("Data-source setting: enabled"), node("Not supplied", "android.widget.Button")
            button.set(field, value)
            root.extend([label, button])
            with self.subTest(field=field), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_enabled_control(root)
        for field, value in (("package", "another.application"), ("bounds", "[0,0][0,0]")):
            root = ET.Element("hierarchy")
            button = node("Not supplied", "android.widget.Button")
            button.set(field, value)
            root.extend([node("Data-source setting: enabled"), button])
            self.assertIsNone(smoke.data_source_enabled_control(root))
        root.append(node("Data-source setting: enabled"))
        with self.assertRaisesRegex(smoke.SmokeFailure, "Ambiguous"):
            smoke.data_source_enabled_control(root)

    def test_data_source_boolean_choice_is_the_true_material_checked_text_row(self):
        root, _, choices = data_source_boolean_fixture()
        self.assertIs(choices[2], smoke.data_source_boolean_choice(root))
        self.assertEqual("android.widget.CheckedTextView", choices[2].get("class"))
        self.assertEqual(["true", "false", "false"], [row.get("checked") for row in choices])

    def test_data_source_boolean_choice_rejects_incomplete_ambiguous_or_stale_dialogs(self):
        for alteration in ("missing", "reordered", "duplicate", "radio", "foreign", "hidden",
                           "disabled", "not_checkable", "none_checked", "two_checked", "already_true"):
            root, listing, choices = data_source_boolean_fixture()
            if alteration == "missing":
                listing.remove(choices[1])
            elif alteration == "reordered":
                listing.remove(choices[1])
                listing.append(choices[1])
            elif alteration == "duplicate":
                listing.append(copy.deepcopy(choices[2]))
            elif alteration == "radio":
                choices[2].set("class", "android.widget.RadioButton")
            elif alteration == "foreign":
                choices[2].set("package", "another.application")
            elif alteration == "hidden":
                choices[2].set("bounds", "[0,0][0,0]")
            elif alteration == "disabled":
                choices[2].set("enabled", "false")
            elif alteration == "not_checkable":
                choices[2].set("checkable", "false")
            elif alteration == "none_checked":
                choices[0].set("checked", "false")
            elif alteration == "two_checked":
                choices[2].set("checked", "true")
            else:
                choices[0].set("checked", "false")
                choices[2].set("checked", "true")
            with self.subTest(alteration=alteration), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_boolean_choice(root)
        root, listing, _ = data_source_boolean_fixture()
        root.remove(listing)
        self.assertIsNone(smoke.data_source_boolean_choice(root))
        root, _, _ = data_source_boolean_fixture()
        root[0].set("text", "Another dialog")
        self.assertIsNone(smoke.data_source_boolean_choice(root))

    def test_data_source_list_row_is_bound_to_its_owned_title_and_list(self):
        root, header, listing, row = data_source_list_fixture()
        text = row.get("text")
        root.append(node(text))
        self.assertIs(row, smoke.data_source_list_row(root, "Saved components", text=text))
        self.assertIs(row, smoke.data_source_list_row(
            root, "Saved components", pattern=r"data_source \u00b7 primary \u00b7 selection_[0-9a-f]{32}"))
        listing.remove(row)
        self.assertIsNone(smoke.data_source_list_row(root, "Saved components", text=text))
        listing.append(row)
        header.set("text", "Different dialog")
        self.assertIsNone(smoke.data_source_list_row(root, "Saved components", text=text))
        for kwargs in ({}, {"text": text, "pattern": ".*"}):
            with self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_list_row(root, "Saved components", **kwargs)

    def test_data_source_list_row_rejects_ambiguity_and_cannot_tap_disabled_rows(self):
        for duplicate in ("header", "listing", "row"):
            root, header, listing, row = data_source_list_fixture()
            if duplicate == "header":
                root.append(copy.deepcopy(header))
            elif duplicate == "listing":
                root.append(copy.deepcopy(listing))
            else:
                listing.append(copy.deepcopy(row))
            with self.subTest(duplicate=duplicate), self.assertRaisesRegex(smoke.SmokeFailure, "Ambiguous"):
                smoke.data_source_list_row(root, "Saved components", text=row.get("text"))
        for field, value in (("package", "another.application"), ("bounds", "[0,0][0,0]")):
            root, _, _, row = data_source_list_fixture()
            row.set(field, value)
            self.assertIsNone(smoke.data_source_list_row(root, "Saved components", text=row.get("text")))
        root, _, _, row = data_source_list_fixture()
        row.set("enabled", "false")
        device = Mock(spec=smoke.Device)
        with tempfile.TemporaryDirectory() as temporary:
            ui = smoke.Ui(device, Path(temporary), {})
            selected = smoke.data_source_list_row(root, "Saved components", text=row.get("text"))
            with self.assertRaisesRegex(smoke.SmokeFailure, "disabled"):
                ui.tap(selected)
        device.shell.assert_not_called()

    def test_data_source_form_presence_needs_both_exact_owned_controls(self):
        title = "data_source \u00b7 primary \u00b7 selection_" + "a" * 32
        root = ET.Element("hierarchy")
        label, commit = node(title), node("Commit local revision", "android.widget.Button")
        root.extend([label, commit])
        self.assertTrue(smoke.data_source_form_present(root, title))
        root.remove(commit)
        self.assertFalse(smoke.data_source_form_present(root, title))
        root.append(commit)
        label.set("package", "another.application")
        self.assertFalse(smoke.data_source_form_present(root, title))
        label.set("package", smoke.PACKAGE)
        commit.set("class", "android.widget.TextView")
        self.assertFalse(smoke.data_source_form_present(root, title))

    def test_data_source_commit_ack_requires_the_actual_text_and_retired_form(self):
        title = "data_source \u00b7 primary \u00b7 selection_" + "a" * 32
        root = ET.Element("hierarchy")
        acknowledgment = node(
            "Local selection revision saved. Compatibility, cost and readiness remain unestablished.")
        root.append(acknowledgment)
        self.assertIs(acknowledgment, smoke.data_source_commit_ack(root, title))
        for remaining in (node(title), node("Commit local revision", "android.widget.Button")):
            root.append(remaining)
            self.assertIsNone(smoke.data_source_commit_ack(root, title))
            root.remove(remaining)
        acknowledgment.set("text", "Saved locally.")
        self.assertIsNone(smoke.data_source_commit_ack(root, title))
        acknowledgment.set("text", smoke.COMPONENT_ACKNOWLEDGMENT)
        acknowledgment.set("package", "another.application")
        self.assertIsNone(smoke.data_source_commit_ack(root, title))
        acknowledgment.set("package", smoke.PACKAGE)
        root.append(copy.deepcopy(acknowledgment))
        with self.assertRaisesRegex(smoke.SmokeFailure, "Ambiguous"):
            smoke.data_source_commit_ack(root, title)

    def test_data_source_selection_identity_requires_the_complete_saved_primary_row(self):
        selection_id = "selection_" + "a" * 32
        text = "data_source \u00b7 primary \u00b7 " + selection_id
        self.assertEqual(selection_id, smoke.data_source_selection_identity(text))
        for value in (None, False, 1, selection_id, text + "\n", " " + text,
                      text.replace("data_source", "compute"), text.replace("primary", "secondary"),
                      text[:-1], text + "a", text.replace("a" * 32, "A" * 32)):
            with self.subTest(value=value), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_selection_identity(value)


    def test_data_source_receipt_requires_all_three_complete_observed_phases(self):
        row = data_source_case_fixture()
        self.assertTrue(smoke.data_source_case_passes(row))
        self.assertEqual(("initial", "configured", "reopened"),
                         tuple(key for key in row["data_source"] if key in ("initial", "configured", "reopened")))
        for candidate in (None, [], True, "", {}, {"id": row["id"], "status": "passed"}):
            with self.subTest(candidate=candidate):
                self.assertFalse(smoke.data_source_case_passes(candidate))
        for key, value in (("id", "acknowledged_save_survives_force_stop"), ("status", "not_run"),
                           ("status", "failed"), ("data_source", None), ("data_source", [])):
            changed = copy.deepcopy(row)
            changed[key] = value
            self.assertFalse(smoke.data_source_case_passes(changed))

    def test_data_source_receipt_rejects_missing_or_unreviewed_observation_keys(self):
        valid = data_source_case_fixture()
        paths = [("data_source",)]
        paths.extend(("data_source", phase) for phase in ("initial", "configured", "reopened"))
        paths.extend(("data_source", name) for name in (
            "add_acknowledgment", "configure_acknowledgment", "reload_acknowledgment"))
        paths.extend(("data_source", phase, "frames") for phase in ("initial", "configured", "reopened"))
        paths.extend(("data_source", phase, "frames", field)
                     for phase in ("initial", "configured", "reopened")
                     for field in ("connector", "minutes", "enabled"))
        paths.append(("process_restart",))
        for path in paths:
            original = valid
            for part in path:
                original = original[part]
            for missing in tuple(original):
                changed = copy.deepcopy(valid)
                target = changed
                for part in path:
                    target = target[part]
                target.pop(missing)
                with self.subTest(path=path, missing=missing):
                    self.assertFalse(smoke.data_source_case_passes(changed))
            changed = copy.deepcopy(valid)
            target = changed
            for part in path:
                target = target[part]
            target["unreviewed"] = "extra observation"
            with self.subTest(path=path, extra=True):
                self.assertFalse(smoke.data_source_case_passes(changed))

    def test_data_source_receipt_cannot_join_other_drafts_selections_or_catalogs(self):
        valid = data_source_case_fixture()
        other_draft = "draft-aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        other_selection = "selection_" + "b" * 32
        for field, value in (
                ("scope", "raw-storage-only"), ("catalog_choice", "data_source \u00b7 another fixture"),
                ("draft_id", "guest-draft"), ("draft_id", other_draft), ("draft_id", None),
                ("selection_id", other_selection), ("selection_id", True),
                ("selection_label", "data_source \u00b7 primary \u00b7 " + other_selection),
                ("selection_label", valid["data_source"]["selection_label"] + "\n")):
            changed = copy.deepcopy(valid)
            changed["data_source"][field] = value
            with self.subTest(field=field, value=value):
                self.assertFalse(smoke.data_source_case_passes(changed))
        for phase in ("initial", "configured", "reopened"):
            for field, value in (("draft_id", other_draft), ("selection_id", other_selection),
                                 ("selection_label", "data_source \u00b7 primary \u00b7 " + other_selection)):
                changed = copy.deepcopy(valid)
                changed["data_source"][phase][field] = value
                with self.subTest(phase=phase, field=field):
                    self.assertFalse(smoke.data_source_case_passes(changed))

    def test_data_source_receipt_requires_omission_typed_values_and_separate_outer_state(self):
        valid = data_source_case_fixture()
        for phase in ("initial", "configured", "reopened"):
            alterations = [
                ("connector_supplied", True), ("connector_supplied", 0),
                ("connector_editor_enabled", True), ("connector_editor_enabled", 0),
                ("connector_text", ""), ("connector_text", "Optional; supply explicitly."),
                ("selection_enabled", True), ("selection_enabled", 0),
                ("refresh_supplied", "true"), ("refresh_editor_enabled", "true")]
            if phase == "initial":
                alterations.extend([
                    ("refresh_supplied", True), ("refresh_supplied", 0),
                    ("refresh_editor_enabled", True), ("refresh_editor_enabled", 0),
                    ("refresh_text", ""), ("refresh_text", "60"),
                    ("refresh_minutes", 0), ("refresh_minutes", False), ("enabled", False)])
            else:
                alterations.extend([
                    ("refresh_supplied", False), ("refresh_supplied", 1),
                    ("refresh_editor_enabled", False), ("refresh_editor_enabled", 1),
                    ("refresh_text", "060"), ("refresh_text", "60 "),
                    ("refresh_minutes", 60.0), ("refresh_minutes", "60"),
                    ("refresh_minutes", 61), ("refresh_minutes", True),
                    ("enabled", False), ("enabled", 1), ("enabled", "True")])
            for field, value in alterations:
                changed = copy.deepcopy(valid)
                changed["data_source"][phase][field] = value
                with self.subTest(phase=phase, field=field, value=value):
                    self.assertFalse(smoke.data_source_case_passes(changed))

    def test_data_source_receipt_binds_each_phase_to_its_distinct_xml_frame_paths(self):
        valid = data_source_case_fixture()
        for phase in ("initial", "configured", "reopened"):
            for field in ("connector", "minutes", "enabled"):
                for key, value in (
                        ("path", "another-phase.xml"), ("path", "../outside.xml"),
                        ("bytes", 0), ("bytes", -1), ("bytes", True), ("bytes", "64"),
                        ("sha256", "a" * 63), ("sha256", "A" * 64), ("sha256", None)):
                    changed = copy.deepcopy(valid)
                    changed["data_source"][phase]["frames"][field][key] = value
                    with self.subTest(phase=phase, field=field, key=key, value=value):
                        self.assertFalse(smoke.data_source_case_passes(changed))
        changed = copy.deepcopy(valid)
        changed["data_source"]["reopened"]["frames"] = copy.deepcopy(
            changed["data_source"]["configured"]["frames"])
        self.assertFalse(smoke.data_source_case_passes(changed))

    def test_data_source_receipt_requires_both_retired_commit_acks_before_reload(self):
        valid = data_source_case_fixture()
        for acknowledgment in ("add_acknowledgment", "configure_acknowledgment"):
            for key, value in (
                    ("text", "Saved locally."), ("text", "Local selection revision saved."),
                    ("form_retired", False), ("form_retired", 1),
                    ("draft_id", "draft-aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")):
                changed = copy.deepcopy(valid)
                changed["data_source"][acknowledgment][key] = value
                with self.subTest(acknowledgment=acknowledgment, key=key):
                    self.assertFalse(smoke.data_source_case_passes(changed))
        for value in (None, {}, {"text": "Saved locally."},
                      {"text": smoke.COMPONENT_ACKNOWLEDGMENT,
                       "draft_id": valid["data_source"]["draft_id"]}):
            changed = copy.deepcopy(valid)
            changed["data_source"]["reload_acknowledgment"] = value
            self.assertFalse(smoke.data_source_case_passes(changed))

    def test_data_source_receipt_requires_two_distinct_observed_decimal_process_ids(self):
        valid = data_source_case_fixture()
        for field in ("terminated_pid", "relaunch_pid"):
            for value in (None, True, 123, "", "0", "00", "0123", "123 456", "-1", "1.0", "\n123", "123\n", "unknown"):
                changed = copy.deepcopy(valid)
                changed["process_restart"][field] = value
                with self.subTest(field=field, value=value):
                    self.assertFalse(smoke.data_source_case_passes(changed))
        changed = copy.deepcopy(valid)
        changed["process_restart"]["relaunch_pid"] = changed["process_restart"]["terminated_pid"]
        self.assertFalse(smoke.data_source_case_passes(changed))
        changed = copy.deepcopy(valid)
        changed["process_restart"]["method"] = "activity recreation"
        self.assertFalse(smoke.data_source_case_passes(changed))

    def test_every_emulation_mode_requires_fifth_case_observations_beyond_passed_status(self):
        for mode in ("software", "kvm", "hvf"):
            receipt = complete_startup_display_fixture()
            receipt.pop("startup_display")
            receipt.pop("avd_name")
            if mode == "software":
                receipt["emulation"] = {
                    "mode": "software", "accel_argument": "off", "boot_timeout_seconds": 900,
                    "unsupported_software_opt_in": True}
            elif mode == "kvm":
                receipt["emulation"] = {
                    "mode": "kvm", "accel_argument": "on", "boot_timeout_seconds": 300,
                    "unsupported_software_opt_in": False}
                receipt["host_acceleration"] = {
                    "exit_code": 0, "stderr": "", "output_truncated": False,
                    "stdout": "accel:\n0\nKVM (version 12) is installed and usable.\naccel\n"}
                receipt["emulator_version"] = "Android emulator version 37.1.11.0 (build_id 15917651) (CL:N/A)"
            smoke.complete_receipt(receipt, "a" * 40, expected_mode=mode)
            for defect in ("bare_status", "missing_reopened", "unretired_form", "same_pid"):
                changed = copy.deepcopy(receipt)
                row = changed["cases"][4]
                if defect == "bare_status":
                    changed["cases"][4] = {"id": row["id"], "status": "passed"}
                elif defect == "missing_reopened":
                    row["data_source"].pop("reopened")
                elif defect == "unretired_form":
                    row["data_source"]["configure_acknowledgment"]["form_retired"] = False
                else:
                    row["process_restart"]["relaunch_pid"] = row["process_restart"]["terminated_pid"]
                with self.subTest(mode=mode, defect=defect), self.assertRaises(smoke.SmokeFailure):
                    smoke.complete_receipt(changed, "a" * 40, expected_mode=mode)

    def test_fifth_case_failure_keeps_the_first_four_results_and_fails_the_whole_report(self):
        receipt = {"status": "failed", "cases": [{"id": name, "status": "not_run"} for name in smoke.CASE_IDS]}
        device, ui = Mock(spec=smoke.Device), Mock(spec=smoke.Ui)
        device.cold_restart.return_value = {
            "terminated_pid": "123", "relaunch_pid": "456", "method": "am force-stop"}
        ui.editor.return_value = node(smoke.PENDING_REQUESTS, "android.widget.EditText")
        ui.text.side_effect = lambda text, **kwargs: node(
            "SyntheticEmulatorDraft\n" + text if text == "Local ID: guest-draft" else text)
        original = smoke.SmokeFailure("DataSource form was not retired")
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            with patch.object(smoke, "Ui", return_value=ui), \
                    patch.object(smoke, "exercise_data_source", side_effect=original) as fifth, \
                    patch.object(smoke, "retain_failure_log") as failure_log, \
                    patch.object(smoke, "retain_case_failure_state") as failure_state:
                with self.assertRaises(smoke.SmokeFailure) as raised:
                    smoke.exercise(device, output, receipt)
            self.assertIs(original, raised.exception)
            fifth.assert_called_once_with(ui, device, receipt["cases"][4])
            failure_log.assert_called_once_with(device, output, receipt)
            failure_state.assert_called_once_with(device, receipt)
            self.assertEqual(["passed"] * 4 + ["failed"], [row["status"] for row in receipt["cases"]])
            self.assertEqual("DataSource form was not retired", receipt["cases"][4]["error"])
            ui.checkpoint.assert_any_call("failure")
            smoke.write_reports(output, receipt)
            suite = ET.parse(output / "junit.xml").getroot()
            self.assertEqual(("5", "1", "0"),
                             (suite.get("tests"), suite.get("failures"), suite.get("skipped")))
            self.assertEqual(list(smoke.CASE_IDS), [row.get("name") for row in suite.findall("testcase")])
            self.assertEqual("DataSource form was not retired", suite.find("testcase/failure").text)
            self.assertEqual(1, len(suite.findall("testcase/failure")))
            self.assertEqual(0, len(suite.findall("testcase/skipped")))


    def test_data_source_scroll_accepts_only_the_declared_container_classes(self):
        device = Mock(spec=smoke.Device)
        device.adb.return_value = subprocess.CompletedProcess([], 0, "", "")
        with tempfile.TemporaryDirectory() as temporary:
            ui = smoke.Ui(device, Path(temporary), {})
            for kind in ("android.widget.ScrollView", "android.widget.ListView"):
                root = ET.Element("hierarchy")
                root.append(node(kind=kind, scrollable="true"))
                self.assertTrue(ui.scroll(root, True, scroll_kind=kind))
                device.adb.assert_called_once_with(
                    "shell", "input", "mouse", "scroll", "88", "50", "--axis", "VSCROLL,-2",
                    timeout=30, check=False)
                device.adb.reset_mock()
            root = ET.Element("hierarchy")
            listing = node(kind="android.widget.ListView", scrollable="true")
            root.append(listing)
            self.assertFalse(ui.scroll(root, True))
            for kind in ("android.widget.EditText", "another.application.List", ""):
                with self.subTest(kind=kind), self.assertRaises(smoke.SmokeFailure):
                    ui.scroll(root, True, scroll_kind=kind)
            device.adb.assert_not_called()
            root.append(copy.deepcopy(listing))
            with self.assertRaisesRegex(smoke.SmokeFailure, "Ambiguous"):
                ui.scroll(root, True, scroll_kind="android.widget.ListView")
            device.adb.assert_not_called()

    def test_data_source_list_action_rereads_the_same_current_row_before_tapping(self):
        initial, _, _, old_row = data_source_list_fixture()
        fresh, _, _, current_row = data_source_list_fixture()
        ui = Mock(spec=smoke.Ui)
        ui.observations = {}
        ui.snapshot.side_effect = [initial, fresh]
        self.assertEqual(current_row.get("text"), smoke.data_source_list_item(
            ui, "Saved components", text=old_row.get("text"), tap=True))
        ui.tap.assert_called_once_with(current_row)
        ui.scroll.assert_not_called()
        self.assertEqual(2, ui.snapshot.call_count)
        trace = ui.observations["data_source_lists"][0]
        self.assertEqual("tapped", trace["status"])
        self.assertEqual(hashlib.sha256(ET.tostring(fresh)).hexdigest(), trace["action_xml_sha256"])
        for replacement in ("row", "title"):
            changed, header, _, changed_row = data_source_list_fixture()
            (changed_row if replacement == "row" else header).set("text", "Different current identity")
            ui = Mock(spec=smoke.Ui)
            ui.observations = {}
            ui.snapshot.side_effect = [initial, changed]
            with self.subTest(replacement=replacement), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_list_item(ui, "Saved components", text=old_row.get("text"), tap=True)
            ui.tap.assert_not_called()
            ui.scroll.assert_not_called()
        title = old_row.get("text")
        first, _, _, _ = data_source_list_fixture(title, "Enable selection")
        conflicting, _, listing, _ = data_source_list_fixture(title, "Enable selection")
        listing.append(node("Disable selection"))
        ui = Mock(spec=smoke.Ui)
        ui.observations = {}
        ui.snapshot.side_effect = [first, conflicting]
        with self.assertRaisesRegex(smoke.SmokeFailure, "Conflicting"):
            smoke.data_source_list_item(ui, title, text="Enable selection")
        ui.tap.assert_not_called()

    def test_data_source_observation_writes_the_actual_xml_and_retains_typed_omission(self):
        for phase in ("initial", "configured", "reopened"):
            fixture = data_source_case_fixture()
            expected = fixture["data_source"][phase]
            identity = {key: expected[key] for key in (
                "draft_id", "selection_id", "selection_label", "selection_enabled")}
            root, _ = data_source_form_fixture(configured=phase != "initial")
            with self.subTest(phase=phase), tempfile.TemporaryDirectory() as temporary:
                ui = Mock(spec=smoke.Ui)
                ui.output, ui.observations = Path(temporary), {}
                ui.snapshot.return_value = root
                actual = smoke.observe_data_source(ui, identity, phase)
                self.assertEqual({key: value for key, value in expected.items() if key != "frames"},
                                 {key: value for key, value in actual.items() if key != "frames"})
                raw = ET.tostring(root, encoding="utf-8", xml_declaration=True)
                for metadata in actual["frames"].values():
                    self.assertEqual(raw, (ui.output / metadata["path"]).read_bytes())
                    self.assertEqual(len(raw), metadata["bytes"])
                    self.assertEqual(hashlib.sha256(raw).hexdigest(), metadata["sha256"])
                self.assertEqual(3, len(list(ui.output.iterdir())))
                fixture["data_source"][phase] = actual
                self.assertTrue(smoke.data_source_case_passes(fixture))
                ui.snapshot.assert_called_once_with()
                ui.scroll.assert_not_called()
                with self.assertRaisesRegex(smoke.SmokeFailure, "Duplicate"):
                    smoke.observe_data_source(ui, identity, phase)
                self.assertEqual(1, ui.snapshot.call_count)

    def test_data_source_observation_rejects_form_replacement_without_writing_mixed_frames(self):
        expected = data_source_case_fixture()["data_source"]["initial"]
        identity = {key: expected[key] for key in (
            "draft_id", "selection_id", "selection_label", "selection_enabled")}
        first, viewport = data_source_form_fixture()
        for child in list(viewport)[1:]:
            viewport.remove(child)
        changed, _ = data_source_form_fixture(
            selection_label="data_source \u00b7 primary \u00b7 selection_" + "b" * 32)
        with tempfile.TemporaryDirectory() as temporary:
            ui = Mock(spec=smoke.Ui)
            ui.output, ui.observations = Path(temporary), {}
            ui.snapshot.side_effect = [first, changed]
            ui.scroll.return_value = True
            with self.assertRaisesRegex(smoke.SmokeFailure, "form changed"):
                smoke.observe_data_source(ui, identity, "initial")
            self.assertEqual([], list(ui.output.iterdir()))
            self.assertEqual(2, ui.snapshot.call_count)
            self.assertEqual(["connector"],
                             ui.observations["data_source_observations"]["initial"]["observed_fields"])

    def test_data_source_frame_names_are_closed_and_existing_evidence_is_not_overwritten(self):
        root, _ = data_source_form_fixture()
        with tempfile.TemporaryDirectory() as temporary:
            ui = Mock(spec=smoke.Ui)
            ui.output = Path(temporary)
            for prefix, name in (("../outside", "connector"), ("09-data-source-initial", "../outside"),
                                 ("unreviewed-phase", "enabled"), ("09-data-source-initial", "raw-secret")):
                with self.subTest(prefix=prefix, name=name), self.assertRaises(smoke.SmokeFailure):
                    smoke.data_source_frame(ui, prefix, name, root)
            self.assertEqual([], list(ui.output.iterdir()))
            path = ui.output / "09-data-source-initial-connector.xml"
            path.write_bytes(b"retained original evidence")
            with self.assertRaises(FileExistsError):
                smoke.data_source_frame(ui, "09-data-source-initial", "connector", root)
            self.assertEqual(b"retained original evidence", path.read_bytes())

if __name__ == "__main__":
    unittest.main()
