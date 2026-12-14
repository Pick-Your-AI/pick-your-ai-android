"""Fictional review claims cannot grant missing source-use evidence."""

import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
REGISTER = ROOT / "docs/source-use/android-source-use-v1.json"
FIXTURE = ROOT / "tests/fixtures/source-use/fictional-catalog.json"
CHECKER = ROOT / "scripts/check_android_source_use.py"


class PromotionDecisionRegression(unittest.TestCase):
    def test_unknown_fictional_source_remains_blocked_for_each_revision(self):
        register_bytes = REGISTER.read_bytes()
        record = json.loads(FIXTURE.read_text())["records"][0]
        digest = hashlib.sha256(register_bytes).hexdigest()
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "proposal.json"
            for material in (record["material_id"], "fictional-catalog-v2"):
                with self.subTest(material=material):
                    proposal = {"profile": "android-source-promotion-proposal/v1",
                                "register_sha256": digest,
                                "source_id": record["source_id"], "material_id": material,
                                "uses": ["commercial_display"]}
                    path.write_text(json.dumps(proposal), encoding="utf-8")
                    result = subprocess.run([sys.executable, str(CHECKER), "--proposal", str(path)],
                                            cwd=directory, capture_output=True, text=True, timeout=10)
                    self.assertEqual(1, result.returncode, result.stderr)
                    receipt = json.loads(result.stdout)
                    self.assertEqual("blocked", receipt["result"])
                    self.assertFalse(receipt["promoted"])
                    self.assertEqual(["unknown_source"], receipt["reason_codes"])
                    self.assertEqual([], receipt["uses"])
        self.assertEqual(register_bytes, REGISTER.read_bytes())

    def test_fictional_review_claims_are_not_proposal_evidence(self):
        register_bytes = REGISTER.read_bytes()
        record = json.loads(FIXTURE.read_text())["records"][0]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "proposal.json"
            for decision in ("research-merged", "reviewed", "publication-approved"):
                with self.subTest(decision=decision):
                    proposal = {"profile": "android-source-promotion-proposal/v1",
                                "register_sha256": hashlib.sha256(register_bytes).hexdigest(),
                                **record, "uses": ["commercial_display"], "review": decision}
                    path.write_text(json.dumps(proposal), encoding="utf-8")
                    result = subprocess.run([sys.executable, str(CHECKER), "--proposal", str(path)],
                                            cwd=directory, capture_output=True, text=True, timeout=10)
                    self.assertEqual(2, result.returncode, result.stderr)
                    self.assertEqual({"result": "invalid_input", "promoted": False,
                                      "reason": "invalid_proposal_fields"},
                                     json.loads(result.stdout))
        self.assertEqual(register_bytes, REGISTER.read_bytes())


if __name__ == "__main__":
    unittest.main()
