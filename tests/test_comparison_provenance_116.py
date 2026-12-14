import copy
import json
from pathlib import Path
import sys
import unittest

HERE = Path(__file__).resolve().parent / "reference" / "comparison_provenance_116"
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent / "catalog_corrections_39"))
from catalog_workflow import Catalog
from comparison import compare


class ComparisonProvenanceTest(unittest.TestCase):
    def setUp(self):
        fixture = json.loads((HERE.parent / "catalog_corrections_39" / "scenario.json").read_text())
        self.catalog = Catalog(fixture)
        self.scenarios = [
            {"build": "saved-build-original", "price_link": "price", "workload": {"requests": 10},
             "period": "month", "currency": "SYN", "deployment": "local"},
            {"build": "saved-build-current-observations", "price_link": "price", "workload": {"requests": 10},
             "period": "month", "currency": "SYN", "deployment": "local"},
        ]

    def test_exact_scenario_and_dated_source_stay_associated(self):
        original = copy.deepcopy(self.scenarios)
        result = compare(self.catalog, self.scenarios, "2030-01-06T00:00:00Z")
        self.scenarios[0]["workload"]["requests"] = 999
        left, right = result["scenarios"]
        self.assertEqual(original[0], left["scenario"])
        self.assertEqual("snapshot-original", left["snapshot"])
        self.assertEqual("price-old", left["price_evidence"]["linked_id"])
        self.assertEqual("fictional-store", left["price_evidence"]["recorded"]["source"])
        self.assertEqual("2030-01-01T00:00:00Z", left["price_evidence"]["recorded"]["as_of"])
        self.assertEqual("stale", left["price_evidence"]["current"]["status"])
        self.assertEqual("price-unknown", right["price_evidence"]["linked_id"])
        self.assertEqual("unknown", right["price_evidence"]["current"]["status"])
        self.assertIsNone(result["savings_claim"])

    def test_different_bases_are_explicit_and_never_claim_savings(self):
        self.scenarios[1].update(workload={"requests": 11}, currency="ALT", period="year", deployment="remote")
        result = compare(self.catalog, self.scenarios, "2030-01-06T00:00:00Z")
        self.assertEqual(["workload", "period", "currency", "deployment"], result["different_conditions"])
        self.assertIsNone(result["savings_claim"])

    def test_reopening_later_does_not_rewrite_prior_result(self):
        before = compare(self.catalog, self.scenarios, "2030-01-01T01:00:00Z")
        saved = copy.deepcopy(before)
        after = compare(self.catalog, self.scenarios, "2030-01-06T00:00:00Z")
        self.assertEqual(saved, before)
        self.assertEqual("fresh", before["scenarios"][0]["price_evidence"]["current"]["status"])
        self.assertEqual("stale", after["scenarios"][0]["price_evidence"]["current"]["status"])
        self.assertEqual("not_yet_observed", before["scenarios"][1]["price_evidence"]["current"]["status"])


if __name__ == "__main__":
    unittest.main()
