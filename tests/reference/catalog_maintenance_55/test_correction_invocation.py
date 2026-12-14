"""Check the documented, offline correction replay against the #39 fixture."""
import json
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[3]
FIXTURE = ROOT / "tests/reference/catalog_corrections_39"


class CorrectionInvocationTest(unittest.TestCase):
    def test_replay_preserves_saved_metadata_and_dated_notices(self):
        result = subprocess.run(
            [sys.executable, str(FIXTURE / "catalog_workflow.py"), str(FIXTURE / "scenario.json")],
            cwd=ROOT, check=True, capture_output=True, text=True,
        )
        views = json.loads(result.stdout)["views"]
        before = views["new_release_leaves_old_pin"]["links"]["engine"]
        corrected = views["first_correction"]["links"]["engine"]
        withdrawn = views["withdrawn_evidence"]["links"]["engine"]
        self.assertEqual(before["recorded"], corrected["recorded"])
        self.assertEqual(corrected["recorded"], withdrawn["recorded"])
        self.assertEqual(before["recorded"]["evidence_id"], "engine-v1")
        self.assertIs(before["recorded"]["value"], True)
        self.assertEqual(before["notices"], [])
        self.assertEqual(corrected["current"], {"status": "superseded", "notice_id": "notice-1"})
        self.assertEqual(corrected["notices"][0]["at"], "2030-01-04T00:00:00Z")
        self.assertIs(corrected["notices"][0]["replacement_evidence"]["value"], False)
        self.assertEqual(withdrawn["current"], {"status": "retracted", "notice_id": "notice-3"})
        self.assertIsNone(withdrawn["notices"][-1]["replacement_evidence"])


if __name__ == "__main__":
    unittest.main()
