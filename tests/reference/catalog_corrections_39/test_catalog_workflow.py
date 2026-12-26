from copy import deepcopy
import json
from pathlib import Path
import unittest

from catalog_workflow import Catalog, replay


FIXTURE = Path(__file__).with_name("scenario.json")
ORIGINAL = "saved-build-original"
FIRST_CORRECTION = "saved-build-first-correction"
DAY_4 = "2030-01-04T00:00:00Z"
DAY_6 = "2030-01-06T00:00:00Z"
DAY_8 = "2030-01-08T00:00:00Z"


class FixtureTest(unittest.TestCase):
    def setUp(self):
        self.scenario = json.loads(FIXTURE.read_text(encoding="utf-8"))
        self.catalog = Catalog(self.scenario)

    def original_preview(self, **overrides):
        request = {
            "build": ORIGINAL,
            "snapshot": "snapshot-original",
            "link": "engine",
            "candidate": "engine-v1-c1",
            "as_of": DAY_4,
            "trigger": "user_reevaluate",
        }
        return self.catalog.preview(**(request | overrides))


class WorkflowTests(FixtureTest):
    def test_same_age_obeys_distinct_source_limits(self):
        links = self.catalog.reopen(ORIGINAL, "2030-01-01T00:59:59Z")["links"]
        self.assertEqual(links["availability"]["current"]["value"], True)
        links = self.catalog.reopen(ORIGINAL, "2030-01-01T01:00:00Z")["links"]
        self.assertEqual(links["availability"]["current"], {
            "status": "stale", "as_of": "2030-01-01T00:00:00Z",
            "expires_at": "2030-01-01T01:00:00Z",
        })
        self.assertEqual(links["price"]["current"], {
            "status": "fresh", "as_of": "2030-01-01T00:00:00Z",
            "expires_at": "2030-01-03T00:00:00Z", "value": 2500,
        })

    def test_new_release_keeps_pinned_observation(self):
        pinned = self.catalog.reopen(ORIGINAL, "2030-01-02T23:59:59Z")["links"]["engine"]
        links = self.catalog.reopen(ORIGINAL, "2030-01-03T00:00:00Z")["links"]
        self.assertEqual(links["engine"], pinned)
        self.assertEqual(links["engine"]["recorded"]["release"], "1.0")
        self.assertEqual(links["engine"]["current"], {"status": "historical"})
        self.assertEqual(links["price"]["current"]["status"], "stale")

    def test_explicit_price_change_keeps_stale_observation(self):
        row = self.catalog.reopen(ORIGINAL, DAY_6)["links"]["price"]
        self.assertEqual(row["recorded"]["value"], 2500)
        self.assertEqual(row["current"], {
            "status": "stale", "as_of": "2030-01-01T00:00:00Z",
            "expires_at": "2030-01-03T00:00:00Z",
        })
        preview = self.catalog.preview(**self.scenario["previews"]["explicit_price_change"])
        self.assertEqual(preview["outcome"], "preview")
        self.assertEqual(preview["recorded"], row["recorded"])
        self.assertEqual((preview["proposed"]["evidence_id"], preview["proposed"]["value"]),
                         ("price-new", 2700))
        self.assertEqual(preview["saved_evaluation"], "recorded-evaluation-1")

    def test_last_known_metadata_and_dated_correction_are_distinct(self):
        before = self.catalog.reopen(ORIGINAL, "2030-01-03T23:59:59Z")["links"]["engine"]
        effective = self.catalog.reopen(ORIGINAL, DAY_4)["links"]["engine"]
        self.assertEqual(before["recorded"], effective["recorded"])
        self.assertIs(effective["recorded"]["value"], True)
        self.assertEqual(before["notices"], [])
        self.assertEqual(effective["current"], {"status": "superseded", "notice_id": "notice-1"})
        self.assertIs(effective["notices"][-1]["replacement_evidence"]["value"], False)

    def test_first_correction_retains_original_and_explicit_false(self):
        row = self.catalog.reopen(ORIGINAL, DAY_4)["links"]["engine"]
        notice, = row["notices"]
        self.assertEqual((row["linked_id"], row["recorded"]["value"]), ("engine-v1", True))
        self.assertEqual((notice["id"], notice["previous"], notice["original"], notice["at"]),
                         ("notice-1", None, "engine-v1", DAY_4))
        self.assertEqual(notice["replacement_evidence"]["value_state"], "provided")
        self.assertIs(notice["replacement_evidence"]["value"], False)
        self.assertEqual(row["current"], {"status": "superseded", "notice_id": "notice-1"})
        preview = self.original_preview()
        self.assertEqual(preview["outcome"], "preview")
        self.assertEqual(preview["proposed"], notice["replacement_evidence"])

    def test_intermediate_pin_remains_valid_until_superseded(self):
        first = self.catalog.reopen(FIRST_CORRECTION, DAY_4)["links"]["engine"]
        before = self.catalog.reopen(FIRST_CORRECTION, "2030-01-05T23:59:59Z")["links"]["engine"]
        after = self.catalog.reopen(FIRST_CORRECTION, DAY_6)["links"]["engine"]
        self.assertEqual(first, before)
        self.assertEqual(first["notices"], [])
        self.assertEqual(first["current"], {"status": "historical"})
        self.assertEqual(after["recorded"], first["recorded"])
        self.assertEqual([notice["id"] for notice in after["notices"]], ["notice-2"])

    def test_supersession_uses_exact_lineage_and_keeps_both_dispositions(self):
        links = self.catalog.reopen(ORIGINAL, DAY_6)["links"]
        first, active = links["engine"]["notices"]
        self.assertEqual((active["id"], active["previous"], active["original"]),
                         ("notice-2", "notice-1", "engine-v1"))
        self.assertEqual((first["replacement"], active["replacement"]),
                         ("engine-v1-c1", "engine-v1-c2"))
        self.assertEqual(links["engine"]["current"], {"status": "superseded", "notice_id": "notice-2"})
        self.assertEqual(links["engine"]["recorded"]["evidence_id"], "engine-v1")
        self.assertIs(first["replacement_evidence"]["value"], False)
        self.assertEqual(active["replacement_evidence"]["value_state"], "unknown")
        self.assertEqual(links["mirror"]["notices"], [])
        release = self.catalog.reopen("saved-build-new-release", DAY_6)["links"]["engine"]
        self.assertEqual(release["recorded"]["evidence_id"], "engine-v2")
        self.assertEqual(release["notices"], [])

    def test_withdrawal_preserves_original_and_removes_active_replacement(self):
        row = self.catalog.reopen(ORIGINAL, DAY_8)["links"]["engine"]
        self.assertEqual(row["current"], {"status": "retracted", "notice_id": "notice-3"})
        self.assertEqual([notice["id"] for notice in row["notices"]],
                         ["notice-1", "notice-2", "notice-3"])
        last = row["notices"][-1]
        self.assertEqual((last["previous"], last["replacement"], last["replacement_evidence"]),
                         ("notice-2", None, None))
        self.assertIs(row["recorded"]["value"], True)

    def test_false_availability_can_be_explicit_and_fresh(self):
        link = self.catalog.reopen("saved-build-current-observations", DAY_6)["links"]["availability"]
        self.assertEqual(link["current"]["status"], "fresh")
        self.assertIs(link["current"]["value"], False)

    def test_reopening_and_preview_do_not_change_saved_inputs(self):
        before = deepcopy(self.scenario)
        saved = self.catalog.reopen(ORIGINAL, DAY_6)
        replay(self.scenario)
        self.assertEqual(self.scenario, before)
        self.assertEqual(self.catalog.reopen(ORIGINAL, DAY_6), saved)

    def test_out_of_order_arrival_preserves_replay(self):
        reordered = deepcopy(self.scenario)
        reordered["corrections"].reverse()
        self.assertEqual(replay(reordered), replay(self.scenario))


class NoInferenceTests(FixtureTest):
    def test_missing_exact_link_has_no_fallback(self):
        link = self.catalog.reopen(ORIGINAL, DAY_6)["links"]["missing_engine"]
        self.assertEqual(link, {
            "linked_id": "engine-v1-exact-absent", "recorded": None,
            "current": {"status": "missing_exact_link"}, "notices": [],
        })

    def test_unanswered_field_provides_no_capability_value(self):
        link = self.catalog.reopen(ORIGINAL, DAY_6)["links"]["missing_field"]
        self.assertNotIn("value", link["recorded"])
        self.assertNotIn("value", link["current"])
        self.assertEqual(link["recorded"]["value_state"], "unanswered")

    def test_unknown_price_has_no_current_value_even_before_expiry(self):
        link = self.catalog.reopen("saved-build-current-observations", DAY_6)["links"]["price"]
        self.assertEqual(link["recorded"]["value"], "unknown")
        self.assertEqual(link["current"]["status"], "unknown")
        self.assertNotIn("value", link["current"])

    def test_no_source_policy_has_no_default_freshness(self):
        link = self.catalog.reopen(ORIGINAL, "2030-01-01T00:00:01Z")["links"]["terms"]
        self.assertEqual(link["current"], {"status": "no_source_policy"})

    def test_future_observation_cannot_fill_saved_link(self):
        link = self.catalog.reopen("saved-build-new-release", "2030-01-02T23:59:59Z")["links"]["engine"]
        self.assertIsNone(link["recorded"])
        self.assertEqual(link["current"], {"status": "not_yet_observed"})

    def test_correction_observation_requires_effective_notice(self):
        link = self.catalog.reopen(FIRST_CORRECTION, "2030-01-03T23:00:00Z")["links"]["engine"]
        self.assertIsNone(link["recorded"])
        self.assertEqual(link["current"], {"status": "correction_not_effective"})
        self.assertEqual(link["notices"], [])

    def test_superseded_correction_cannot_be_selected(self):
        self.assertEqual(self.original_preview(as_of=DAY_6), {
            "outcome": "denied", "reason": "active_replacement_required",
        })

    def test_unknown_active_replacement_cannot_trigger_reevaluation(self):
        self.assertEqual(self.original_preview(candidate="engine-v1-c2", as_of=DAY_6), {
            "outcome": "denied", "reason": "unresolved_evidence",
        })

    def test_withdrawn_evidence_has_no_preview_candidate(self):
        self.assertEqual(self.original_preview(candidate="engine-v1-c2", as_of=DAY_8), {
            "outcome": "denied", "reason": "active_replacement_required",
        })

    def test_different_release_cannot_replace_pinned_fact(self):
        self.assertEqual(self.original_preview(candidate="engine-v2"), {
            "outcome": "denied", "reason": "candidate_identity_mismatch",
        })

    def test_pinned_fact_does_not_select_same_identity_without_notice(self):
        fixture = deepcopy(self.scenario)
        fixture["corrections"].clear()
        self.catalog = Catalog(fixture)
        self.assertEqual(self.original_preview(), {
            "outcome": "denied", "reason": "pinned_requires_correction",
        })

    def test_inference_and_implicit_reevaluation_are_denied(self):
        for trigger in ("run_inference", None):
            with self.subTest(trigger=trigger):
                self.assertEqual(self.original_preview(trigger=trigger), {
                    "outcome": "denied", "reason": "explicit_reevaluation_required",
                })

    def test_request_bound_to_other_snapshot_is_denied(self):
        self.assertEqual(self.original_preview(snapshot="snapshot-first-correction"), {
            "outcome": "denied", "reason": "snapshot_mismatch",
        })

    def test_current_candidate_at_expiry_is_denied(self):
        query = self.scenario["previews"]["explicit_price_change"] | {"as_of": "2030-01-07T00:00:00Z"}
        self.assertEqual(self.catalog.preview(**query), {
            "outcome": "denied", "reason": "candidate_not_current",
        })

    def test_explicit_reevaluation_still_requires_source_permission(self):
        self.assertEqual(self.original_preview(link="availability", candidate="stock-new", as_of=DAY_6), {
            "outcome": "denied", "reason": "source_trigger_unapproved",
        })


class LineageRejectionTests(FixtureTest):
    def reject(self, correction_index, edits, reason):
        self.scenario["corrections"][correction_index].update(edits)
        with self.assertRaisesRegex(ValueError, reason):
            Catalog(self.scenario)

    def test_duplicate_event_id(self):
        self.reject(1, {"id": "notice-1"}, "duplicate correction id")

    def test_forked_predecessor(self):
        self.reject(1, {"previous": None}, "correction order or predecessor mismatch")

    def test_simultaneous_corrections(self):
        self.reject(1, {"at": DAY_4}, "correction order or predecessor mismatch")

    def test_replacement_from_another_release(self):
        self.reject(0, {"replacement": "engine-v2"}, "replacement identity mismatch")

    def test_replacement_from_another_source(self):
        self.reject(0, {"replacement": "engine-v1-mirror"}, "replacement identity mismatch")

    def test_replacement_must_exist(self):
        self.reject(0, {"replacement": "unavailable-correction"}, "missing replacement evidence")

    def test_replacement_cannot_reuse_prior_evidence(self):
        self.reject(1, {"replacement": "engine-v1-c1"}, "replacement evidence reused in lineage")

    def test_replacement_observed_after_notice(self):
        self.scenario["evidence"]["engine-v1-c1"]["as_of"] = "2030-01-04T00:00:01Z"
        with self.assertRaisesRegex(ValueError, "replacement observation out of order"):
            Catalog(self.scenario)

    def test_retraction_cannot_name_replacement(self):
        self.reject(2, {"replacement": "engine-v1-c2"}, "invalid correction disposition")

    def test_chain_cannot_silently_restart_after_retraction(self):
        self.scenario["corrections"].append({
            "id": "notice-4", "original": "engine-v1", "previous": "notice-3",
            "replacement": "engine-v1-c1", "disposition": "superseded",
            "at": "2030-01-09T00:00:00Z",
        })
        with self.assertRaisesRegex(ValueError, "correction follows retraction"):
            Catalog(self.scenario)


if __name__ == "__main__":
    unittest.main()
