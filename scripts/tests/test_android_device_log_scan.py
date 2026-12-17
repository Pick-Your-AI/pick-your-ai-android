"""Host-only checks of the installed device-log scan for saved draft text; no Android or subprocess."""

from decimal import Decimal
import importlib.util
import json
from pathlib import Path
import subprocess
import unittest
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
        self.assertEqual({"exit_code": 0, "timed_out": None, "characters": len(MAIN), "lines": 4, "records": 3,
                          "first_epoch": "1765958400.100000", "last_epoch": "1765958470.000000",
                          "seeded_hits": {value: 0 for value in SEEDED}}, scan["buffers"]["main"])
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


class DeviceLogCommandsTest(unittest.TestCase):
    def device(self, replies):
        device = smoke.Device.__new__(smoke.Device)
        calls = []

        def adb(*args, timeout=30, check=True):
            calls.append((args, timeout, check))
            reply = replies[args]
            if isinstance(reply, BaseException):
                raise reply
            return reply

        device.adb = adb
        device.verify_identity = Mock()
        return device, calls

    def test_the_marker_is_fresh_and_written_under_its_tag(self):
        device, calls = self.device({})
        device.adb = lambda *args, **kwargs: calls.append(args) or subprocess.CompletedProcess(args, 0, "", "")
        first, second = device.mark_device_log(), device.mark_device_log()
        self.assertRegex(first, r"seed-[0-9a-f]{32}")
        self.assertNotEqual(first, second)
        self.assertEqual(("shell", "log", "-t", smoke.DEVICE_LOG_MARKER_TAG, first), calls[0])
        self.assertEqual(2, device.verify_identity.call_count)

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
                         [args for args, _, _ in calls])
        self.assertEqual({(smoke.DEVICE_LOG_TIMEOUT_SECONDS, False)},
                         {(timeout, check) for _, timeout, check in calls[1:]})
        self.assertEqual("4242", read["preview_pid"])
        self.assertEqual("4242", smoke.device_log_scan(read, MARKER, SEEDED)["preview_pid"])
        self.assertEqual({"timed_out": True}, read["crash"])
        self.assertEqual({"exit_code": 0, "stdout": MAIN}, read["main"])
        self.assertEqual(["crash buffer was not read"],
                         smoke.device_log_leak_problems(smoke.device_log_scan(read, MARKER, SEEDED), SEEDED))


if __name__ == "__main__":
    unittest.main()
