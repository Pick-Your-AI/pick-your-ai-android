"""Host-only checks of the installed cloud-backup refusal case; no Android or subprocess."""

import importlib.util
from pathlib import Path
import subprocess
import unittest
from unittest.mock import Mock

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("cloud_backup_smoke", ROOT / "scripts/android_emulator_smoke.py")
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)

PACKAGE = smoke.PACKAGE
DUMPSYS = f"""Packages:
  Package [{PACKAGE}] (1a2b3c):
    userId=10190
    pkg=Package{{4d5e6f {PACKAGE}}}
    codePath=/data/app/~~abc==/{PACKAGE}-def==
    flags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA ]
    privateFlags=[ PRIVATE_FLAG_ACTIVITIES_RESIZE_MODE_RESIZEABLE ALLOW_AUDIO_PLAYBACK_CAPTURE ]
"""
TRANSPORTS = f"""    com.android.localtransport/.LocalTransportService
  * {smoke.LOCAL_TRANSPORT}
"""
BACKUPNOW = f"""Running incremental backup for 1 requested packages.
Package {PACKAGE} with result: Backup is not allowed
Backup finished with result: Success
"""


def observation(**changes):
    observed = {"package": PACKAGE, "transport": smoke.LOCAL_TRANSPORT, "package_flags": DUMPSYS,
                "running_pid": "4242", "user_setup_complete": "1", "transport_parameters": "null",
                "enabled_before": "Backup Manager currently disabled", "enable": "Backup Manager now enabled",
                "enabled": smoke.BACKUP_ENABLED, "select_transport": "Selected transport " + smoke.LOCAL_TRANSPORT,
                "transports": TRANSPORTS,
                "backupnow": {"exit_code": 0, "stdout": BACKUPNOW, "stderr": ""}}
    observed.update(changes)
    return observed


class CloudBackupRefusalPredicateTest(unittest.TestCase):
    def test_a_refused_backup_of_the_running_preview_passes(self):
        self.assertEqual([], smoke.cloud_backup_refusal_problems(observation()))

    def test_flags_are_read_from_flag_lines_only(self):
        self.assertEqual([["DEBUGGABLE", "HAS_CODE", "ALLOW_CLEAR_USER_DATA"]],
                         smoke.package_flag_tokens(DUMPSYS))
        self.assertEqual([["HAS_CODE"]], smoke.package_flag_tokens("    pkgFlags=[ HAS_CODE ]"))

    def test_a_package_that_allows_backup_fails_even_when_the_result_is_a_refusal(self):
        dumpsys = DUMPSYS.replace("HAS_CODE ALLOW_CLEAR_USER_DATA", "HAS_CODE ALLOW_CLEAR_USER_DATA ALLOW_BACKUP")
        self.assertEqual(["installed package allows backup"],
                         smoke.cloud_backup_refusal_problems(observation(package_flags=dumpsys)))

    def test_missing_or_unrelated_flags_cannot_pass(self):
        for dumpsys in ("", "Unable to find package: " + PACKAGE, "    flags=[ ]",
                        "    privateFlags=[ HAS_CODE ]"):
            with self.subTest(dumpsys=dumpsys):
                self.assertEqual(["installed package flags not found"],
                                 smoke.cloud_backup_refusal_problems(observation(package_flags=dumpsys)))

    def test_the_preview_process_must_be_running(self):
        for pid in ("", "4242 4343", "none"):
            with self.subTest(pid=pid):
                self.assertEqual(["preview process not running"],
                                 smoke.cloud_backup_refusal_problems(observation(running_pid=pid)))

    def test_device_transfer_or_other_transport_parameters_fail(self):
        for value in ("is_device_transfer=true", "is_encrypted=true", ""):
            with self.subTest(value=value):
                self.assertEqual(["local transport parameters are set"],
                                 smoke.cloud_backup_refusal_problems(observation(transport_parameters=value)))

    def test_a_disabled_backup_manager_cannot_pass_as_a_refusal(self):
        disabled = observation(enabled="Backup Manager currently disabled",
                               backupnow={"exit_code": 0, "stderr": "",
                                          "stdout": "Running incremental backup for 1 requested packages.\n"
                                                    "Backup finished with result: Backup is not allowed\n"})
        self.assertEqual(["backup manager not enabled",
                          "expected one backupnow result for the preview package, found 0"],
                         smoke.cloud_backup_refusal_problems(disabled))

    def test_another_selected_transport_fails(self):
        other = TRANSPORTS.replace("  * ", "    ").replace("    com.android.localtransport/.LocalTransportService",
                                                          "  * com.android.localtransport/.LocalTransportService")
        self.assertEqual(["local transport not selected"],
                         smoke.cloud_backup_refusal_problems(observation(transports=other)))

    def test_only_a_refusal_for_the_preview_package_passes(self):
        cases = {
            BACKUPNOW.replace("Backup is not allowed", "Success"):
                ["backupnow result for the preview package was 'Success'"],
            BACKUPNOW.replace("Backup is not allowed", "Transport error"):
                ["backupnow result for the preview package was 'Transport error'"],
            BACKUPNOW.replace(PACKAGE, "com.example.other"):
                ["expected one backupnow result for the preview package, found 0"],
            BACKUPNOW + f"Package {PACKAGE} with result: Success\n":
                ["expected one backupnow result for the preview package, found 2"],
            "": ["expected one backupnow result for the preview package, found 0"],
        }
        for stdout, expected in cases.items():
            with self.subTest(stdout=stdout):
                changed = observation(backupnow={"exit_code": 0, "stdout": stdout, "stderr": ""})
                self.assertEqual(expected, smoke.cloud_backup_refusal_problems(changed))

    def test_missing_observations_fail(self):
        self.assertEqual(["no backup observation"], smoke.cloud_backup_refusal_problems(None))
        self.assertIn("no backupnow result", smoke.cloud_backup_refusal_problems(observation(backupnow=None)))
        self.assertEqual(6, len(smoke.cloud_backup_refusal_problems({})))


class RequestCloudBackupTest(unittest.TestCase):
    def device(self, enabled_before, dumpsys=DUMPSYS):
        device = smoke.Device.__new__(smoke.Device)
        calls = []
        replies = {("dumpsys", "package", PACKAGE): dumpsys, ("pidof", PACKAGE): "4242\n",
                   ("settings", "get", "secure", "user_setup_complete"): "1\n",
                   ("settings", "get", "secure", smoke.LOCAL_TRANSPORT_PARAMETERS): "null\n",
                   ("bmgr", "enable", "true"): "Backup Manager now enabled\n",
                   ("bmgr", "enable", "false"): "Backup Manager now disabled\n",
                   ("bmgr", "transport", smoke.LOCAL_TRANSPORT): "Selected transport\n",
                   ("bmgr", "list", "transports"): TRANSPORTS, ("bmgr", "backupnow", PACKAGE): BACKUPNOW}
        state = {"enabled": enabled_before}

        def adb(*args, timeout=30, check=True):
            self.assertEqual("shell", args[0])
            calls.append((args[1:], timeout, check))
            if args[1:] == ("bmgr", "enabled"):
                out = smoke.BACKUP_ENABLED if state["enabled"] else "Backup Manager currently disabled"
            else:
                out = replies[args[1:]]
                if args[1:3] == ("bmgr", "enable"):
                    state["enabled"] = args[3] == "true"
            return subprocess.CompletedProcess(args, 0, out, "")

        device.adb = adb
        device.verify_identity = Mock()
        return device, calls, state

    def test_backup_is_requested_for_the_preview_only_and_the_disabled_state_is_put_back(self):
        device, calls, state = self.device(enabled_before=False)
        observed = device.request_cloud_backup({})
        device.verify_identity.assert_called_once()
        self.assertEqual([], smoke.cloud_backup_refusal_problems(observed))
        commands = [args for args, _, _ in calls]
        self.assertEqual(("bmgr", "backupnow", PACKAGE), commands[-2])
        self.assertEqual(("bmgr", "enable", "false"), commands[-1])
        self.assertLess(commands.index(("bmgr", "transport", smoke.LOCAL_TRANSPORT)),
                        commands.index(("bmgr", "list", "transports")))
        backup_call = calls[-2]
        self.assertEqual((smoke.BACKUP_COMMAND_TIMEOUT_SECONDS, False), backup_call[1:])
        self.assertFalse(state["enabled"])
        self.assertEqual("Backup Manager now disabled", observed["enable_restored"])
        self.assertNotIn(("bmgr", "wipe"), [args[:2] for args in commands])

    def test_only_flag_lines_are_kept_so_a_long_dump_cannot_lose_them(self):
        long_dump = DUMPSYS + "    Dexopt state:\n" + "      path: /data/app/base.apk\n" * 5000
        device, _, _ = self.device(enabled_before=False, dumpsys=long_dump)
        observed = device.request_cloud_backup({})
        self.assertEqual("flags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA ]", observed["package_flags"])
        self.assertEqual([], smoke.cloud_backup_refusal_problems(observed))
        device, _, _ = self.device(enabled_before=False,
                                   dumpsys=long_dump.replace("HAS_CODE", "HAS_CODE ALLOW_BACKUP"))
        self.assertEqual(["installed package allows backup"],
                         smoke.cloud_backup_refusal_problems(device.request_cloud_backup({})))

    def test_an_already_enabled_backup_manager_is_left_enabled(self):
        device, calls, state = self.device(enabled_before=True)
        observed = device.request_cloud_backup({})
        self.assertNotIn(("bmgr", "enable", "false"), [args for args, _, _ in calls])
        self.assertNotIn("enable_restored", observed)
        self.assertTrue(state["enabled"])

    def test_the_disabled_state_is_put_back_when_the_request_fails(self):
        device, calls, state = self.device(enabled_before=False)
        original = device.adb

        def failing(*args, **kwargs):
            if args[1:3] == ("bmgr", "backupnow"):
                raise subprocess.TimeoutExpired("adb", smoke.BACKUP_COMMAND_TIMEOUT_SECONDS)
            return original(*args, **kwargs)

        device.adb = failing
        observed = {}
        with self.assertRaises(subprocess.TimeoutExpired):
            device.request_cloud_backup(observed)
        self.assertFalse(state["enabled"])
        self.assertEqual(("bmgr", "enable", "false"), calls[-1][0])
        # What was seen before the timeout stays on the caller's row.
        self.assertEqual("null", observed["transport_parameters"])
        self.assertEqual("Backup Manager currently disabled", observed["enabled_before"])
        self.assertTrue(observed["backupnow"]["timed_out"])
        self.assertEqual("Backup Manager now disabled", observed["enable_restored"])

    def test_an_earlier_failing_command_still_leaves_its_predecessors_on_the_row(self):
        device, _, state = self.device(enabled_before=False)
        original = device.adb

        def failing(*args, **kwargs):
            if args[1:] == ("bmgr", "list", "transports"):
                raise smoke.SmokeFailure("adb failed (1)")
            return original(*args, **kwargs)

        device.adb = failing
        observed = {}
        with self.assertRaises(smoke.SmokeFailure):
            device.request_cloud_backup(observed)
        self.assertEqual("1", observed["user_setup_complete"])
        self.assertEqual(smoke.BACKUP_ENABLED, observed["enabled"])
        self.assertNotIn("backupnow", observed)
        self.assertFalse(state["enabled"])

    def test_the_case_sits_between_the_acknowledged_save_and_later_edits(self):
        ids = list(smoke.CASE_IDS)
        self.assertEqual(ids.index("acknowledged_save_survives_force_stop") + 1,
                         ids.index("saved_draft_refused_by_cloud_backup"))
        self.assertEqual(5, len(ids))
        workflow = (ROOT / ".github/workflows/core.yml").read_text()
        self.assertIn("All five installed AOSP-emulator cases passed", workflow)


if __name__ == "__main__":
    unittest.main()
