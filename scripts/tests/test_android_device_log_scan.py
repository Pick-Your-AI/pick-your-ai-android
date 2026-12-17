"""Host-only checks of the installed device-log scan for saved draft text; no Android or subprocess."""

from decimal import Decimal
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import unittest
import unittest.mock
from unittest.mock import Mock

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("device_log_smoke", ROOT / "scripts/android_emulator_smoke.py")
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)

SEEDED = smoke.SEEDED_DRAFT_TEXT
MARKER = "seed-0123456789abcdef"
MAIN = ("--------- beginning of main\n"
        "  1765958400.100000  1000  1000 I ActivityManager: Start proc 4242:ai.pickyour.android.preview\n"
        f"  1765958460.250000  2000  2000 I {smoke.DEVICE_LOG_MARKER_TAG}: {MARKER}\n"
        "  1765958470.000000  4242  4242 I Choreographer: Skipped 30 frames!\n")
SYSTEM = ("--------- beginning of system\n"
          "  1765958300.000000  1000  1100 I ActivityTaskManager: Displayed ai.pickyour.android.preview/.Main\n")
EVENTS = "  1765958350.000000  1000  1100 I am_proc_start: [0,4242,10190,ai.pickyour.android.preview]\n"


def buffers(**changes):
    value = {"main": {"exit_code": 0, "stdout": MAIN}, "system": {"exit_code": 0, "stdout": SYSTEM},
             "crash": {"exit_code": 0, "stdout": ""}, "events": {"exit_code": 0, "stdout": EVENTS}}
    value.update(changes)
    return value


def problems(**changes):
    return smoke.device_log_leak_problems(smoke.device_log_scan(buffers(**changes), MARKER, SEEDED), SEEDED)


class DeviceLogScanTest(unittest.TestCase):
    def test_a_clean_log_that_reaches_back_to_the_marker_passes(self):
        scan = smoke.device_log_scan(buffers(), MARKER, SEEDED)
        self.assertEqual([], smoke.device_log_leak_problems(scan, SEEDED))
        self.assertEqual("1765958460.250000", scan["marker_epoch"])
        self.assertEqual({"exit_code": 0, "timed_out": None, "stderr_tail": None,
                          "characters": len(MAIN), "lines": 4, "records": 3,
                          "first_epoch": "1765958400.100000", "last_epoch": "1765958470.000000",
                          "seeded_hits": {value: 0 for value in SEEDED},
                          "harness_dump_hits": {value: 0 for value in SEEDED}}, scan["buffers"]["main"])
        self.assertEqual(0, scan["buffers"]["crash"]["records"])
        self.assertIsNone(scan["buffers"]["crash"]["first_epoch"])

    def test_the_scan_keeps_counts_and_tags_but_never_message_text(self):
        leaked = SYSTEM + "  1765958465.000000  1000  1100 W InputMethod: text=SyntheticObjective\n"
        dumped = json.dumps(smoke.device_log_scan(buffers(system={"exit_code": 0, "stdout": leaked}), MARKER, SEEDED))
        for fragment in ("ActivityTaskManager", "Choreographer", "Start proc", "Skipped", "text="):
            self.assertNotIn(fragment, dumped)
        # Only the tag of a line that held seeded text is kept, to say where it came from.
        self.assertIn('"tag": "InputMethod"', dumped)

    def test_each_seeded_value_is_found_in_any_buffer_whatever_its_case(self):
        for value in SEEDED:
            for name in smoke.DEVICE_LOG_BUFFERS:
                with self.subTest(value=value, buffer=name):
                    text = buffers()[name]["stdout"] + f"  1765958465.000000  9  9 D Tag: {value.upper()}!\n"
                    self.assertEqual([f"seeded value '{value}' appears 1 time(s) in the {name} buffer",
                                      f"{name} buffer sources: Tag/D pid 9 x1"],
                                     problems(**{name: {"exit_code": 0, "stdout": text}}))

    def test_a_value_that_spans_a_wrapped_line_end_is_not_claimed_absent_by_line(self):
        # Whole-buffer matching, so a value logged over a continuation line still counts.
        text = MAIN + "  1765958466.000000  9  9 D Tag: first line\n    SyntheticContext\n"
        self.assertEqual(["seeded value 'SyntheticContext' appears 1 time(s) in the main buffer",
                          "main buffer sources: Tag/D pid 9 x1"],
                         problems(main={"exit_code": 0, "stdout": text}))

    def test_sources_name_tag_priority_and_process_but_never_the_message(self):
        text = MAIN + ("  1765958465.000000  4242  4250 V TextView with spaces : typed SyntheticObjective\n"
                       "  1765958466.000000  4242  4250 V TextView with spaces : typed SyntheticObjective again\n"
                       "  1765958467.000000   777   777 I InputDispatcher: syntheticcontext\n")
        scan = smoke.device_log_scan(buffers(main={"exit_code": 0, "stdout": text}), MARKER, SEEDED)
        self.assertEqual([{"tag": "TextView with spaces", "priority": "V", "pid": "4242", "lines": 2},
                          {"tag": "InputDispatcher", "priority": "I", "pid": "777", "lines": 1}],
                         scan["buffers"]["main"]["seeded_sources"])
        self.assertNotIn("typed", json.dumps(scan))
        self.assertNotIn("seeded_sources", scan["buffers"]["system"])

    def test_the_harness_screen_dump_is_counted_apart_from_the_app(self):
        dump = ("  1765958465.000000  3520  3520 I AccessibilityNodeInfoDumper: "
                "node text=SyntheticEmulatorDraft SyntheticObjective\n"
                "  1765958466.000000  3544  3544 I AccessibilityNodeInfoDumper: text=SyntheticEmulatorDraft\n")
        found = buffers(main={"exit_code": 0, "stdout": MAIN + dump}, preview_pid="4242")
        scan = smoke.device_log_scan(found, MARKER, SEEDED)
        main = scan["buffers"]["main"]
        self.assertEqual([], smoke.device_log_leak_problems(scan, SEEDED))
        self.assertEqual({"SyntheticEmulatorDraft": 2, "SyntheticObjective": 1, "SyntheticContext": 0},
                         main["harness_dump_hits"])
        self.assertEqual({value: 0 for value in SEEDED}, main["seeded_hits"])
        self.assertNotIn("seeded_sources", main)
        self.assertNotIn("node text", json.dumps(scan))

    def test_the_dump_tag_from_the_preview_process_still_counts_against_the_app(self):
        line = "  1765958465.000000  4242  4250 I AccessibilityNodeInfoDumper: SyntheticContext\n"
        found = buffers(main={"exit_code": 0, "stdout": MAIN + line}, preview_pid="4242")
        self.assertEqual(["seeded value 'SyntheticContext' appears 1 time(s) in the main buffer",
                          "main buffer sources: AccessibilityNodeInfoDumper/I pid 4242 x1"],
                         smoke.device_log_leak_problems(smoke.device_log_scan(found, MARKER, SEEDED), SEEDED))

    def test_a_dump_continuation_line_stays_with_the_dump_record(self):
        lines = ("  1765958465.000000  3520  3520 I AccessibilityNodeInfoDumper: node\n"
                 "    SyntheticObjective\n"
                 "  1765958466.000000  9  9 D Other: SyntheticObjective\n")
        scan = smoke.device_log_scan(buffers(main={"exit_code": 0, "stdout": MAIN + lines}, preview_pid="4242"),
                                     MARKER, SEEDED)
        self.assertEqual(1, scan["buffers"]["main"]["harness_dump_hits"]["SyntheticObjective"])
        self.assertEqual(1, scan["buffers"]["main"]["seeded_hits"]["SyntheticObjective"])
        self.assertEqual([{"tag": "Other", "priority": "D", "pid": "9", "lines": 1}],
                         scan["buffers"]["main"]["seeded_sources"])

    def test_a_missing_marker_fails(self):
        main = MAIN.replace(MARKER, "seed-other")
        self.assertEqual(["seeding marker not found in the main buffer"],
                         problems(main={"exit_code": 0, "stdout": main}))

    def test_the_marker_counts_only_under_its_own_tag(self):
        main = MAIN.replace(smoke.DEVICE_LOG_MARKER_TAG, "SomeOtherTag")
        self.assertEqual(["seeding marker not found in the main buffer"],
                         problems(main={"exit_code": 0, "stdout": main}))

    def test_a_buffer_that_rotated_past_the_marker_fails(self):
        rotated = "  1765958461.000000  1000  1100 I ActivityTaskManager: later\n"
        self.assertEqual(["events buffer no longer reaches back to the seeding marker"],
                         problems(events={"exit_code": 0, "stdout": rotated}))

    def test_a_crash_buffer_that_starts_after_the_marker_is_not_a_rotation(self):
        crash = "  1765958462.000000  9  9 E AndroidRuntime: FATAL EXCEPTION: main\n"
        self.assertEqual([], problems(crash={"exit_code": 0, "stdout": crash}))

    def test_an_unread_timed_out_or_failed_buffer_fails(self):
        self.assertEqual(["crash buffer was not read"], problems(crash={"timed_out": True}))
        self.assertEqual(["system buffer was not read"], problems(system={}))
        self.assertEqual(["events buffer read exited 1"], problems(events={"exit_code": 1, "stdout": EVENTS}))

    def test_a_failed_read_keeps_its_stderr(self):
        scan = smoke.device_log_scan(buffers(events={"exit_code": 1, "stdout": "", "stderr_tail": "logcat: denied"}),
                                     MARKER, SEEDED)
        self.assertEqual("logcat: denied", scan["buffers"]["events"]["stderr_tail"])

    def test_no_observation_or_no_seeded_values_fails(self):
        self.assertEqual(["no device log observation"], smoke.device_log_leak_problems(None, SEEDED))
        self.assertEqual(["no device log observation"], smoke.device_log_leak_problems({}, SEEDED))
        scan = smoke.device_log_scan(buffers(), MARKER, SEEDED)
        self.assertEqual(["no seeded values to look for"], smoke.device_log_leak_problems(scan, ()))

    def test_epoch_parsing_skips_headers_and_continuations(self):
        self.assertEqual(Decimal("1765958400.100000"),
                         smoke.device_log_epoch("  1765958400.100000  1000  1000 I Tag: message"))
        self.assertIsNone(smoke.device_log_epoch("--------- beginning of main"))
        self.assertIsNone(smoke.device_log_epoch("    continuation text"))

    def test_the_seeded_values_are_the_ones_the_save_case_types(self):
        source = (ROOT / "scripts/android_emulator_smoke.py").read_text(encoding="utf-8")
        for label, value in zip(("TITLE_LABEL", "OBJECTIVE_LABEL", "CONTEXT_LABEL"), SEEDED):
            self.assertEqual(1, source.count(f'ui.enter({label}, "{value}")'), value)


class CommandDecodingTest(unittest.TestCase):
    def test_only_an_explicit_policy_relaxes_strict_decoding(self):
        completed = subprocess.CompletedProcess(["x"], 0, "", "")
        with unittest.mock.patch.object(smoke.subprocess, "run", return_value=completed) as run:
            smoke.command(["x"], check=False)
            smoke.command(["x"], check=False, errors="replace")
        self.assertNotIn("errors", run.call_args_list[0].kwargs)
        self.assertEqual("replace", run.call_args_list[1].kwargs["errors"])

    def test_an_undecodable_dump_is_still_scanned(self):
        script = "import sys; sys.stdout.buffer.write(b'  1.000000  1  1 I Tag: \\xff SyntheticContext\\n')"
        result = smoke.command([sys.executable, "-c", script], check=False, errors="replace")
        self.assertIn("\ufffd", result.stdout)
        self.assertEqual(1, result.stdout.count("SyntheticContext"))


class DeviceLogCommandsTest(unittest.TestCase):
    def device(self, replies):
        device = smoke.Device.__new__(smoke.Device)
        calls = []

        def adb(*args, timeout=30, check=True, errors=None):
            calls.append((args, timeout, check, errors))
            reply = replies[args]
            if isinstance(reply, BaseException):
                raise reply
            return reply

        device.adb = adb
        device.verify_identity = Mock()
        return device, calls

    RESIZE = ("logcat", "-b", "main", "-b", "system", "-b", "events", "-G", "16M")
    SIZES = ("logcat", "-b", "main", "-b", "system", "-b", "events", "-g")

    def marking_device(self, resize_code=0):
        device, calls = self.device({})
        device.receipt = {}

        def adb(*args, **kwargs):
            calls.append((args, kwargs))
            if args == self.RESIZE:
                return subprocess.CompletedProcess(args, resize_code, "", "" if resize_code == 0 else "Permission denied")
            if args == self.SIZES:
                return subprocess.CompletedProcess(args, 0, "main: ring buffer is 16 MiB\n", "")
            return subprocess.CompletedProcess(args, 0, "", "")

        device.adb = adb
        return device, calls

    def test_the_marker_is_fresh_and_written_under_its_tag_after_the_buffers_grow(self):
        device, calls = self.marking_device()
        first, second = device.mark_device_log(), device.mark_device_log()
        self.assertRegex(first, r"seed-[0-9a-f]{32}")
        self.assertNotEqual(first, second)
        self.assertEqual([self.RESIZE, self.SIZES, ("shell", "log", "-t", smoke.DEVICE_LOG_MARKER_TAG, first)],
                         [args for args, _ in calls[:3]])
        self.assertEqual({"timeout": smoke.DEVICE_LOG_TIMEOUT_SECONDS, "check": False, "errors": "replace"},
                         calls[0][1])
        self.assertEqual(("main", "system", "events"), smoke.DEVICE_LOG_CONTINUOUS_BUFFERS)
        self.assertEqual({"requested": "16M", "exit_code": 0, "stderr_tail": "",
                          "reported": "main: ring buffer is 16 MiB\n", "report_exit_code": 0},
                         device.receipt["device_log_buffer_size"])
        self.assertEqual(2, device.verify_identity.call_count)

    def test_a_refused_resize_stops_before_any_marker_or_typing(self):
        device, calls = self.marking_device(resize_code=1)
        with self.assertRaisesRegex(smoke.SmokeFailure, "Could not enlarge the device log buffers: Permission denied"):
            device.mark_device_log()
        self.assertNotIn("log", [args[1] for args, _ in calls if args[0] == "shell"])
        self.assertEqual(1, device.receipt["device_log_buffer_size"]["exit_code"])

    def test_each_buffer_is_dumped_once_and_a_timeout_is_kept_per_buffer(self):
        replies = {("logcat", "-b", name, "-d", "-v", "epoch"):
                   subprocess.CompletedProcess(name, 0, buffers()[name]["stdout"], "")
                   for name in smoke.DEVICE_LOG_BUFFERS}
        replies[("logcat", "-b", "crash", "-d", "-v", "epoch")] = subprocess.TimeoutExpired("logcat", 60)
        replies[("shell", "pidof", smoke.PACKAGE)] = subprocess.CompletedProcess("pidof", 0, "4242\n", "")
        device, calls = self.device(replies)
        read = device.read_device_log()
        device.verify_identity.assert_called_once()
        self.assertEqual([("shell", "pidof", smoke.PACKAGE)] +
                         [("logcat", "-b", name, "-d", "-v", "epoch") for name in smoke.DEVICE_LOG_BUFFERS],
                         [args for args, *_ in calls])
        self.assertEqual({(smoke.DEVICE_LOG_TIMEOUT_SECONDS, False, "replace")},
                         {(timeout, check, errors) for _, timeout, check, errors in calls[1:]})
        self.assertEqual("4242", read["preview_pid"])
        self.assertEqual("4242", smoke.device_log_scan(read, MARKER, SEEDED)["preview_pid"])
        self.assertEqual({"timed_out": True, "stderr_tail": ""}, read["crash"])
        self.assertEqual({"exit_code": 0, "stdout": MAIN, "stderr_tail": ""}, read["main"])
        self.assertEqual(["crash buffer was not read"],
                         smoke.device_log_leak_problems(smoke.device_log_scan(read, MARKER, SEEDED), SEEDED))


if __name__ == "__main__":
    unittest.main()
