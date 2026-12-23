"""Benign offline diagnostic fixtures; never run ADB, fork, signal or alter a host."""
import copy
import hashlib
import math
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

import test_android_system_bar_evidence as fixtures

SMOKE = fixtures.SMOKE
GOOD = fixtures.taskbar_text()
BAD = GOOD.replace('        availableHeightPx:', 'availableHeightPx:')


class Clock:
    def __init__(self):
        self.value = 0.0

    def now(self):
        return self.value

    def advance(self, seconds):
        self.value += seconds


class ScriptedDevice(fixtures.WindowDevice):
    def __init__(self, clock):
        super().__init__()
        self.clock = clock
        self.plan = []
        self.events = []

    def read_taskbar(self, *, timeout):
        result = self.adb(*SMOKE.SYSTEM_BAR_TASKBAR_QUERY, timeout=timeout, check=False)
        return subprocess.CompletedProcess(result.args, result.returncode,
            result.stdout.encode() if isinstance(result.stdout, str) else result.stdout,
            result.stderr.encode() if isinstance(result.stderr, str) else result.stderr)

    def adb(self, *arguments, timeout, check):
        if arguments == SMOKE.SYSTEM_BAR_TASKBAR_QUERY:
            self.calls.append((arguments, timeout, check))
            self.events.append('taskbar')
            value, elapsed = self.plan.pop(0) if self.plan else (GOOD, 0.1)
            self.clock.advance(elapsed)
            if isinstance(value, Exception):
                raise value
            if isinstance(value, subprocess.CompletedProcess):
                return value
            return subprocess.CompletedProcess([], 0, value, '')
        self.events.append('window' if arguments == SMOKE.SYSTEM_BAR_WINDOW_QUERY else 'lightbar')
        self.clock.advance(0.1)
        result = super().adb(*arguments, timeout=timeout, check=check)
        if getattr(self, 'next_taskbar_start', None) is not None and arguments == SMOKE.SYSTEM_BAR_LIGHTBAR_QUERY:
            self.clock.value = self.next_taskbar_start
            self.next_taskbar_start = None
        return result


class TaskbarRecaptureTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        fixtures.SystemBarEvidenceTests.setUpClass()
        cls.fixture = fixtures.SystemBarEvidenceTests()

    def capture(self, output, plan, *, bad_pixels=False, base_time=0.0, target_taskbar_start=None):
        self.fixture.write_checkpoints(output, bad=bad_pixels)
        originals = {p.name: p.read_bytes() for p in output.iterdir()}
        receipt = self.fixture.receipt()
        clock = Clock()
        device = ScriptedDevice(clock)
        target = SMOKE.SYSTEM_BAR_CHECKPOINTS[1]
        for index, name in enumerate(SMOKE.SYSTEM_BAR_CHECKPOINTS):
            start = base_time + index * 20.0
            receipt['system_bar_png_captures'][name] = {'clock': 'host_monotonic', 'start': start, 'end': start + 0.1}
            clock.value = start + 1.0
            device.next_taskbar_start = target_taskbar_start if name == target else None
            device.plan = list(plan) if name == target else []
            device.events.append(name)
            with mock.patch.object(SMOKE.time, 'monotonic', side_effect=clock.now):
                SMOKE.retain_system_bar_window(device, output, receipt, name)
            device.events.append('returned-before-next-action')
        self.assertEqual({name: (output / name).read_bytes() for name in originals}, originals)
        return receipt, device, target

    def qualify(self, output, receipt):
        SMOKE.qualify_system_bar_evidence(output, receipt)
        self.assertTrue(SMOKE.system_bar_evidence_passes(receipt['system_bar_evidence'], artifact_root=output))

    def test_first_bad_second_valid_is_selected_without_replacing_first(self):
        self.assertFalse(SMOKE.taskbar_state_fields_pass(BAD))
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, device, name = self.capture(output, [(BAD, 1.0), (GOOD, 0.5)])
            state = receipt['system_bar_evidence']
            recapture = state.get('taskbar_recaptures', {}).get(name, {})
            self.assertEqual(recapture.get('selected_attempt'), 2)
            first = state['taskbar_observations'][name]
            self.assertEqual(first['command']['stdout_tail'], BAD)
            self.assertEqual((output / first['retained_text_file']).read_bytes(), BAD.encode())
            self.assertEqual(recapture['attempts'][0], first)
            self.assertEqual(recapture['attempts'][1]['command']['timeout_seconds'], 4.0)
            events = device.events[device.events.index(name):]
            self.assertEqual(events[:6], [name, 'window', 'lightbar', 'taskbar', 'taskbar', 'returned-before-next-action'])
            self.qualify(output, receipt)
            self.assertFalse(SMOKE.system_bar_evidence_passes(state), 'A recapture cannot qualify without its retained files')

    def test_valid_first_read_never_recaptures(self):
        with tempfile.TemporaryDirectory() as folder:
            receipt, device, _ = self.capture(Path(folder), [(GOOD, 0.1)])
            self.assertNotIn('taskbar_recaptures', receipt['system_bar_evidence'])
            self.assertEqual(sum(args == SMOKE.SYSTEM_BAR_TASKBAR_QUERY for args, _, _ in device.calls), 4)
            self.qualify(Path(folder), receipt)

    def test_both_bad_reads_remain_failed_with_two_raw_files(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, device, name = self.capture(output, [(BAD, 0.5), (BAD, 0.5)])
            capture = receipt['system_bar_evidence']['taskbar_recaptures'][name]
            self.assertEqual(len(capture['attempts']), 2)
            self.assertIsNone(capture['selected_attempt'])
            self.assertEqual((output / (name + '.taskbar.txt')).read_bytes(), BAD.encode())
            self.assertEqual((output / (name + '.taskbar-attempt-2.txt')).read_bytes(), BAD.encode())
            with self.assertRaises(SMOKE.SmokeFailure): self.qualify(output, receipt)

    def test_exhausted_budget_does_not_start_another_read(self):
        with tempfile.TemporaryDirectory() as folder:
            receipt, device, _ = self.capture(Path(folder), [(BAD, 5.0)])
            self.assertEqual(sum(args == SMOKE.SYSTEM_BAR_TASKBAR_QUERY for args, _, _ in device.calls), 4)
            with self.assertRaises(SMOKE.SmokeFailure): self.qualify(Path(folder), receipt)

    def test_late_success_does_not_reset_the_absolute_budget(self):
        with tempfile.TemporaryDirectory() as folder:
            receipt, _, name = self.capture(Path(folder), [(BAD, 3.0), (GOOD, 3.0)])
            capture = receipt['system_bar_evidence']['taskbar_recaptures'][name]
            self.assertEqual(capture['attempts'][1]['command']['timeout_seconds'], 2.0)
            self.assertIsNone(capture['selected_attempt'])
            with self.assertRaises(SMOKE.SmokeFailure): self.qualify(Path(folder), receipt)

    def test_timeout_bytes_are_retained_exactly_and_never_retried(self):
        raw, stderr = b'partial\r\n\xff\r', b'failure\x80\r\n'
        failure = subprocess.TimeoutExpired(['synthetic-read'], 5, output=raw, stderr=stderr)
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, device, name = self.capture(output, [(failure, 0.5)])
            first = receipt['system_bar_evidence']['taskbar_observations'][name]
            self.assertEqual((output / first['retained_text_file']).read_bytes(), raw)
            self.assertEqual((output / first['raw_streams']['stderr']['file']).read_bytes(), stderr)
            self.assertEqual(first['raw_streams']['stdout']['sha256'], hashlib.sha256(raw).hexdigest())
            self.assertFalse(first['raw_streams']['stdout']['utf8_valid'])
            self.assertEqual(first['error']['type'], 'TimeoutExpired')
            self.assertEqual(sum(args == SMOKE.SYSTEM_BAR_TASKBAR_QUERY for args, _, _ in device.calls), 4)

    def test_second_timeout_transport_and_command_failures_remain_unselected(self):
        failures = [subprocess.TimeoutExpired(['synthetic-read'], 4.5, output=b'partial\xff', stderr=b''),
                    OSError('synthetic unavailable'), subprocess.CompletedProcess([], 1, GOOD, ''),
                    subprocess.CompletedProcess([], 0, GOOD, 'synthetic stderr')]
        for failure in failures:
            with self.subTest(failure=type(failure).__name__), tempfile.TemporaryDirectory() as folder:
                receipt, device, name = self.capture(Path(folder), [(BAD, 0.5), (failure, 0.5)])
                capture = receipt['system_bar_evidence']['taskbar_recaptures'][name]
                self.assertEqual(len(capture['attempts']), 2)
                self.assertIsNone(capture['selected_attempt'])
                self.assertEqual(sum(args == SMOKE.SYSTEM_BAR_TASKBAR_QUERY for args, _, _ in device.calls), 5)
                with self.assertRaises(SMOKE.SmokeFailure): self.qualify(Path(folder), receipt)

    def test_transport_error_does_not_recapture(self):
        with tempfile.TemporaryDirectory() as folder:
            receipt, device, _ = self.capture(Path(folder), [(OSError('synthetic transport unavailable'), 0.1)])
            self.assertNotIn('taskbar_recaptures', receipt['system_bar_evidence'])
            self.assertEqual(sum(args == SMOKE.SYSTEM_BAR_TASKBAR_QUERY for args, _, _ in device.calls), 4)

    def test_command_failure_marker_does_not_recapture(self):
        with tempfile.TemporaryDirectory() as folder:
            receipt, device, _ = self.capture(Path(folder), [(BAD + '\nDUMP TIMEOUT\n', 0.1)])
            self.assertNotIn('taskbar_recaptures', receipt['system_bar_evidence'])
            self.assertEqual(sum(args == SMOKE.SYSTEM_BAR_TASKBAR_QUERY for args, _, _ in device.calls), 4)

    def test_attempt_selection_checkpoint_and_order_tampering_reject(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(output, [(BAD, 1.0), (GOOD, 0.5)])
            self.qualify(output, receipt)
            original = receipt['system_bar_evidence']
            for change in ('missing', 'extra', 'selected-first', 'wrong-checkpoint', 'png', 'xml', 'reordered', 'overlap', 'duration', 'deadline', 'following-capture'):
                with self.subTest(change=change):
                    state = copy.deepcopy(original)
                    capture = state['taskbar_recaptures'][name]
                    if change == 'missing': capture['attempts'].pop()
                    if change == 'extra': capture['attempts'].append(copy.deepcopy(capture['attempts'][1]))
                    if change == 'selected-first': capture['selected_attempt'] = 1
                    if change == 'wrong-checkpoint': capture['checkpoint'] = SMOKE.SYSTEM_BAR_CHECKPOINTS[0]
                    if change in ('png', 'xml'): capture['attempts'][1][change + '_sha256'] = 'f' * 64
                    if change == 'reordered': capture['attempts'].reverse()
                    if change == 'overlap': capture['attempts'][1]['timing']['start'] = capture['attempts'][0]['timing']['start']
                    if change == 'duration': capture['attempts'][1]['command']['seconds'] = 0.0
                    if change == 'deadline': capture['deadline'] += 1.0
                    if change == 'following-capture': state['window_observations'][SMOKE.SYSTEM_BAR_CHECKPOINTS[2]]['png_capture']['start'] = 1.0
                    self.assertFalse(SMOKE.system_bar_evidence_passes(state, artifact_root=output))

    def test_changed_or_missing_retained_bytes_reject(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(output, [(BAD, 0.5), (GOOD, 0.5)])
            self.qualify(output, receipt)
            state = receipt['system_bar_evidence']
            for row in state['taskbar_recaptures'][name]['attempts']:
                for stream in ('stdout', 'stderr'):
                    path = output / row['raw_streams'][stream]['file']
                    original = path.read_bytes()
                    path.write_bytes(original + b'changed')
                    self.assertFalse(SMOKE.system_bar_evidence_passes(state, artifact_root=output))
                    path.unlink()
                    self.assertFalse(SMOKE.system_bar_evidence_passes(state, artifact_root=output))
                    path.write_bytes(original)

    def test_changed_original_png_or_xml_cannot_bind_a_recapture(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(output, [(BAD, 0.5), (GOOD, 0.5)])
            self.qualify(output, receipt)
            for suffix in ('png', 'xml'):
                path = output / (name + '.' + suffix)
                original = path.read_bytes()
                path.write_bytes(bytes([original[0] ^ 1]) + original[1:])
                self.assertFalse(SMOKE.system_bar_evidence_passes(receipt['system_bar_evidence'], artifact_root=output))
                path.write_bytes(original)

    def test_selected_recapture_cannot_rescue_prior_observation_failure(self):
        for prior in ('window_observations', 'light_bar_observations'):
            with self.subTest(prior=prior), tempfile.TemporaryDirectory() as folder:
                receipt, _, name = self.capture(Path(folder), [(BAD, 0.5), (GOOD, 0.5)])
                receipt['system_bar_evidence'][prior][name]['command']['exit_code'] = 1
                with self.assertRaises(SMOKE.SmokeFailure): self.qualify(Path(folder), receipt)

    def test_app_case_failure_still_blocks_complete_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            receipt, _, _ = self.capture(Path(folder), [(BAD, 0.5), (GOOD, 0.5)])
            self.qualify(Path(folder), receipt)
            receipt.update(scope='owned-installed-aosp-emulator', status='passed',
                           cases=[{'id': name, 'status': 'failed' if index == 1 else 'passed'} for index, name in enumerate(SMOKE.CASE_IDS)])
            with self.assertRaisesRegex(SMOKE.SmokeFailure, 'smoke case'):
                SMOKE.complete_receipt(receipt, receipt['source_commit'], artifact_root=Path(folder))

    def test_successful_recapture_does_not_rescue_failed_pixels(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(output, [(BAD, 0.5), (GOOD, 0.5)], bad_pixels=True)
            self.assertEqual(receipt['system_bar_evidence']['taskbar_recaptures'][name]['selected_attempt'], 2)
            with self.assertRaises(SMOKE.SmokeFailure): self.qualify(output, receipt)
            self.assertEqual([row['status'] for row in receipt['system_bar_evidence']['pairs'].values()], ['failed_contrast', 'failed_contrast'])

    def test_boolean_timeout_and_malformed_transport_do_not_qualify(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(output, [(BAD, 4.0), (GOOD, 0.5)])
            self.qualify(output, receipt)
            for change in ('timeout', 'transport'):
                state = copy.deepcopy(receipt['system_bar_evidence'])
                second = state['taskbar_recaptures'][name]['attempts'][1]
                if change == 'timeout': second['command']['timeout_seconds'] = True
                else: second['raw_streams']['stdout']['transport'] = []
                self.assertFalse(SMOKE.system_bar_evidence_passes(state, artifact_root=output))

    def test_existing_raw_file_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            name = SMOKE.SYSTEM_BAR_CHECKPOINTS[1]
            path = output / (name + '.taskbar.txt')
            path.write_bytes(b'original retained observation\r\n')
            receipt, device, _ = self.capture(output, [(BAD, 0.5), (GOOD, 0.5)])
            self.assertEqual(path.read_bytes(), b'original retained observation\r\n')
            self.assertIn('error', receipt['system_bar_evidence']['taskbar_observations'][name])
            self.assertNotIn('taskbar_recaptures', receipt['system_bar_evidence'])

    def test_binary_device_read_preserves_crlf_and_uses_only_fixed_query(self):
        clock = Clock()
        process = mock.Mock()
        process.poll.return_value = None
        device = SMOKE.Device(Path('/never-run/adb'), {}, process, 'synthetic-owned-avd', {})
        raw = GOOD.replace('\n', '\r\n').encode()
        with tempfile.TemporaryDirectory() as folder:
            row = {'attempt': 1, 'command': {'timeout_seconds': 5}, 'retained_text_file': 'synthetic.taskbar.txt',
                   'timing': {'clock': 'host_monotonic', 'start': 0.0}}
            def read(*args, **kwargs):
                self.assertEqual(args[0], ['/never-run/adb', '-s', SMOKE.SERIAL, *SMOKE.SYSTEM_BAR_TASKBAR_QUERY])
                self.assertFalse(kwargs.get('text', False))
                self.assertEqual(kwargs['timeout'], 5)
                clock.advance(0.25)
                return subprocess.CompletedProcess(args[0], 0, raw, b'')
            with mock.patch.object(SMOKE.subprocess, 'run', side_effect=read), mock.patch.object(SMOKE.time, 'monotonic', side_effect=clock.now):
                SMOKE.retain_taskbar_attempt(device, Path(folder), row)
            self.assertEqual((Path(folder) / row['retained_text_file']).read_bytes(), raw)
            self.assertEqual(row['retained_text_sha256'], hashlib.sha256(raw).hexdigest())
            self.assertTrue(row['parser_passed'])

    def test_monotonic_float_rounding_before_at_and_after_deadline(self):
        start = 1022.836518
        deadline = start + 5
        self.assertGreater(deadline - start, 5)
        after_1ulp = math.nextafter(deadline, math.inf) - (start + 1.0)
        for label, elapsed2, should_pass in (
                ('before', 3.0, True),
                ('at', 4.0, True),
                ('after-1ulp', after_1ulp, False),
                ('after', 4.001, False)):
            with self.subTest(label=label), tempfile.TemporaryDirectory() as folder:
                output = Path(folder)
                receipt, _, name = self.capture(
                    output, [(BAD, 1.0), (GOOD, elapsed2)],
                    base_time=1000.0, target_taskbar_start=start)
                state = receipt['system_bar_evidence']
                capture = state['taskbar_recaptures'][name]
                self.assertEqual(state['taskbar_observations'][name]['timing']['start'], start)
                self.assertEqual(capture['attempts'][0]['command']['timeout_seconds'], 5)
                if should_pass:
                    if label == 'at':
                        self.assertEqual(capture['timing']['end'], capture['deadline'])
                        self.assertGreater(capture['timing']['end'] - capture['timing']['start'], 5)
                    self.assertEqual(capture['selected_attempt'], 2)
                    self.qualify(output, receipt)
                else:
                    self.assertGreater(capture['timing']['end'], capture['deadline'])
                    self.assertIsNone(capture['selected_attempt'])
                    with self.assertRaises(SMOKE.SmokeFailure):
                        self.qualify(output, receipt)

    def test_zero_elapsed_first_attempt_clamps_second_timeout_without_exceeding_five(self):
        start = 1022.836518
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(
                output, [(BAD, 0.0), (GOOD, 1.0)],
                base_time=1000.0, target_taskbar_start=start)
            capture = receipt['system_bar_evidence']['taskbar_recaptures'][name]
            self.assertEqual(capture['attempts'][1]['command']['timeout_seconds'], 5.0)
            self.assertEqual(capture['selected_attempt'], 2)
            self.qualify(output, receipt)

    def test_timeout_tampering_on_first_or_second_attempt_rejects(self):
        start = 1022.836518
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            receipt, _, name = self.capture(
                output, [(BAD, 1.0), (GOOD, 4.0)],
                base_time=1000.0, target_taskbar_start=start)
            self.qualify(output, receipt)
            original = receipt['system_bar_evidence']
            cases = (
                ('first-four', 0, 4),
                ('first-rounded', 0, (start + 5) - start),
                ('first-bool', 0, True),
                ('second-five', 1, 5.0),
                ('second-short', 1, 3.0),
            )
            for label, attempt_index, value in cases:
                with self.subTest(label=label):
                    state = copy.deepcopy(original)
                    state['taskbar_recaptures'][name]['attempts'][attempt_index]['command']['timeout_seconds'] = value
                    self.assertFalse(SMOKE.system_bar_evidence_passes(state, artifact_root=output))
            late_state = copy.deepcopy(original)
            late_capture = late_state['taskbar_recaptures'][name]
            late_capture['timing']['end'] = math.nextafter(late_capture['deadline'], math.inf)
            self.assertFalse(SMOKE.system_bar_evidence_passes(late_state, artifact_root=output))


if __name__ == '__main__':
    unittest.main()
