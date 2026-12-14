"""Offline #91 acceptance example: a fictional preview is not a release receipt.

This exercises the existing delivery ledger validator with in-memory data only.
The invented evidence is neither an artifact nor a signature, and establishes no
publisher identity, custody, release provenance or acceptance.
"""
import copy
import importlib.util
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('ledger_check', ROOT / 'scripts/check_delivery_ledger.py')
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)


class ReleaseEvidenceExample(unittest.TestCase):
    def test_unsigned_preview_cannot_complete_signed_release_criteria(self):
        baseline = json.loads((ROOT / 'docs/delivery/criterion-evidence.json').read_text())
        validator.validate(baseline)
        issue = next(item for item in baseline['issues'] if item['number'] == 91)
        self.assertTrue(all(c['status'] == 'incomplete' and not c['completion_evidence']
                            for c in issue['criteria']))
        for criterion_index in range(len(issue['criteria'])):
            with self.subTest(criterion=issue['criteria'][criterion_index]['id']):
                candidate = copy.deepcopy(baseline)
                claimed = next(item for item in candidate['issues'] if item['number'] == 91)
                criterion = claimed['criteria'][criterion_index]
                criterion.update(status='complete', completion_evidence=['fictional-unsigned-preview'],
                                 remaining_engineering='', external_prerequisites=[])
                with self.assertRaises(ValueError):
                    validator.validate(candidate)


if __name__ == '__main__':
    unittest.main()
