"""Host-side guard tests for the installed cold restart; these do not install or run an Android app."""

import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("cold_restart_smoke", ROOT / "scripts/android_emulator_smoke.py")
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)

MESSAGE = "Force-stop did not terminate the preview"


class FakeClock:
    def __init__(self):
        self.now = 0.0
        self.sleeps = 0

    def monotonic(self):
        return self.now

    def sleep(self, seconds):
        self.sleeps += 1
        self.now += seconds


class FakeDevice:
    """A Device whose adb shell answers pidof from a script: old pid, then the polls after force-stop."""

    def __init__(self, polls_alive, clock):
        self.clock, self.alive_left, self.calls, self.launched = clock, polls_alive, [], False

    def verify_identity(self):
        pass

    def launch(self):
        self.launched = True

    def shell(self, *args, **kwargs):
        self.calls.append(args)
        if args[:1] != ("pidof",):
            return ""
        if self.launched:
            return "5678"
        if "force-stop" not in [a[1] for a in self.calls if len(a) > 1 and a[0] == "am"]:
            return "1234"
        if self.alive_left is None or self.alive_left > 0:
            self.alive_left = None if self.alive_left is None else self.alive_left - 1
            return "1234"
        return ""


def restart(polls_alive):
    clock = FakeClock()
    device = FakeDevice(polls_alive, clock)
    device.wait_for_process_exit = lambda: smoke.Device.wait_for_process_exit(device)
    device.FORCE_STOP_REAP_SECONDS = smoke.Device.FORCE_STOP_REAP_SECONDS
    device.FORCE_STOP_POLL_SECONDS = smoke.Device.FORCE_STOP_POLL_SECONDS
    with patch.object(smoke.time, "monotonic", clock.monotonic), patch.object(smoke.time, "sleep", clock.sleep):
        try:
            return smoke.Device.cold_restart(device), clock, device
        except smoke.SmokeFailure as error:
            return error, clock, device


class ColdRestartReapTest(unittest.TestCase):
    def test_a_process_gone_at_once_passes_without_waiting(self):
        result, clock, _ = restart(0)
        self.assertEqual({"terminated_pid": "1234", "relaunch_pid": "5678", "method": "am force-stop"}, result)
        self.assertEqual(0, clock.sleeps)

    def test_a_process_still_dying_for_a_few_polls_passes(self):
        result, clock, device = restart(3)
        self.assertEqual("1234", result["terminated_pid"])
        self.assertEqual(3, clock.sleeps)
        self.assertTrue(device.launched)

    def test_a_process_that_goes_just_inside_the_deadline_passes(self):
        polls = int(smoke.Device.FORCE_STOP_REAP_SECONDS / smoke.Device.FORCE_STOP_POLL_SECONDS) - 2
        result, _, _ = restart(polls)
        self.assertEqual("5678", result["relaunch_pid"])

    def test_a_process_that_never_goes_still_fails_with_the_same_message_and_does_not_relaunch(self):
        result, clock, device = restart(None)
        self.assertIsInstance(result, smoke.SmokeFailure)
        self.assertEqual(MESSAGE, str(result))
        self.assertFalse(device.launched)
        self.assertEqual(60, clock.sleeps)
        self.assertGreaterEqual(clock.now, smoke.Device.FORCE_STOP_REAP_SECONDS)
        self.assertLess(clock.now, smoke.Device.FORCE_STOP_REAP_SECONDS + 1)


if __name__ == "__main__":
    unittest.main()
