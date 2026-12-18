"""Fictional catalog identities must never pass the current offline gate."""

import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "tests/fixtures/source-use/fictional-catalog.json"
REGISTER = ROOT / "docs/source-use/android-source-use-v1.json"
COMMAND = ROOT / "scripts/check_android_source_use.py"


class SyntheticCatalogTest(unittest.TestCase):
    def test_every_fictional_record_and_use_is_rejected(self):
        fixture = json.loads(FIXTURE.read_text(encoding="utf-8"))
        register_bytes = REGISTER.read_bytes()
        register = json.loads(register_bytes)
        uses = fixture["intended_uses"]
        self.assertEqual(register["intended_uses"], uses)
        self.assertEqual(2, len(fixture["records"]))
        self.assertEqual(len(fixture["records"]),
                         len({row["source_id"] for row in fixture["records"]}))
        known = {row["source_id"] for row in register["records"]}
        with tempfile.TemporaryDirectory() as directory:
            proposal_file = Path(directory) / "proposal.json"
            for record in fixture["records"]:
                self.assertNotIn(record["source_id"], known)
                for use in uses:
                    with self.subTest(source=record["source_id"], use=use):
                        proposal = {
                            "profile": "android-source-promotion-proposal/v1",
                            "register_sha256": hashlib.sha256(register_bytes).hexdigest(),
                            **record,
                            "uses": [use],
                        }
                        proposal_file.write_text(json.dumps(proposal), encoding="utf-8")
                        result = subprocess.run(
                            [sys.executable, str(COMMAND), "--proposal", str(proposal_file)],
                            cwd=directory, capture_output=True, text=True, timeout=10,
                        )
                        self.assertEqual(1, result.returncode, result.stderr)
                        receipt = json.loads(result.stdout)
                        self.assertFalse(receipt["promoted"])
                        self.assertEqual("blocked", receipt["result"])
                        self.assertEqual(["unknown_source"], receipt["reason_codes"])
                        self.assertEqual([], receipt["uses"])
        self.assertEqual(register_bytes, REGISTER.read_bytes())


if __name__ == "__main__":
    unittest.main()
