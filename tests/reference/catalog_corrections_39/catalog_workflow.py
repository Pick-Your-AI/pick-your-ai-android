"""Offline reader for fictional catalog links and exact correction notices."""

import argparse
from collections import defaultdict
from datetime import UTC, datetime, timedelta
import json
from pathlib import Path


IDENTITY_FIELDS = ("item", "release", "source", "field", "kind")
DATE_FORMAT = "%Y-%m-%dT%H:%M:%SZ"


def timestamp(value):
    return datetime.strptime(value, DATE_FORMAT).replace(tzinfo=UTC)


def identity(record):
    return tuple(record[field] for field in IDENTITY_FIELDS)


def value_state(record):
    if record.get("value") is None:
        return "unanswered"
    if record["value"] == "unknown":
        return "unknown"
    return "provided"


class Catalog:
    def __init__(self, scenario):
        self.evidence = scenario["evidence"]
        self.snapshots = scenario["snapshots"]
        self.builds = scenario["builds"]
        self.policies = scenario["policies"]
        self.corrections = self._index_corrections(scenario["corrections"])

    def _index_corrections(self, events):
        by_original = defaultdict(list)
        event_ids = set()
        for event in events:
            event_id = event["id"]
            if event_id in event_ids:
                raise ValueError("duplicate correction id")
            event_ids.add(event_id)
            by_original[event["original"]].append(event)

        index = {}
        for original_id, lineage in by_original.items():
            original = self.evidence.get(original_id)
            if original is None:
                raise ValueError("missing original evidence")
            index[original_id] = lineage, 0
            lineage.sort(key=lambda event: timestamp(event["at"]))
            last_at = timestamp(original["as_of"])
            previous = None
            replaced = original
            for position, event in enumerate(lineage, start=1):
                at = timestamp(event["at"])
                if at <= last_at or event["previous"] != (previous and previous["id"]):
                    raise ValueError("correction order or predecessor mismatch")
                if previous and previous["disposition"] == "retracted":
                    raise ValueError("correction follows retraction")
                replacement_id = event["replacement"]
                if event["disposition"] == "superseded":
                    replacement = self.evidence.get(replacement_id)
                    if replacement is None:
                        raise ValueError("missing replacement evidence")
                    if identity(replacement) != identity(original):
                        raise ValueError("replacement identity mismatch")
                    if replacement_id in by_original or replacement_id in index:
                        raise ValueError("replacement evidence reused in lineage")
                    observed_at = timestamp(replacement["as_of"])
                    if not timestamp(replaced["as_of"]) < observed_at <= at:
                        raise ValueError("replacement observation out of order")
                    index[replacement_id] = lineage, position
                    replaced = replacement
                elif event["disposition"] != "retracted" or replacement_id is not None:
                    raise ValueError("invalid correction disposition")
                last_at, previous = at, event
        return index

    def _evidence_packet(self, evidence_id):
        record = self.evidence[evidence_id]
        return {**record, "evidence_id": evidence_id, "value_state": value_state(record)}

    def _notices(self, evidence_id, as_of):
        lineage, offset = self.corrections.get(evidence_id, ((), 0))
        notices = []
        for event in lineage[offset:]:
            if timestamp(event["at"]) > as_of:
                break
            replacement = event["replacement"]
            notices.append({
                **event,
                "replacement_evidence": self._evidence_packet(replacement) if replacement else None,
            })
        return notices

    def _view_link(self, evidence_id, as_of):
        record = self.evidence.get(evidence_id)
        if record is None or timestamp(record["as_of"]) > as_of:
            status = "missing_exact_link" if record is None else "not_yet_observed"
            return {"linked_id": evidence_id, "recorded": None,
                    "current": {"status": status}, "notices": []}
        lineage, offset = self.corrections.get(evidence_id, ((), 0))
        if offset and timestamp(lineage[offset - 1]["at"]) > as_of:
            return {"linked_id": evidence_id, "recorded": None,
                    "current": {"status": "correction_not_effective"}, "notices": []}

        recorded = self._evidence_packet(evidence_id)
        notices = self._notices(evidence_id, as_of)
        if notices:
            active_notice = notices[-1]
            current = {"status": active_notice["disposition"], "notice_id": active_notice["id"]}
        elif record["kind"] == "pinned":
            current = {"status": "historical"}
        else:
            current = self._freshness(recorded, as_of)
        return {"linked_id": evidence_id, "recorded": recorded,
                "current": current, "notices": notices}

    def _freshness(self, recorded, as_of):
        policy = self.policies.get(recorded["source"])
        if policy is None:
            return {"status": "no_source_policy"}
        expires = timestamp(recorded["as_of"]) + timedelta(seconds=policy["max_age_seconds"])
        if as_of >= expires:
            status = "stale"
        elif recorded["value_state"] != "provided":
            status = recorded["value_state"]
        else:
            status = "fresh"
        result = {"status": status, "as_of": recorded["as_of"],
                  "expires_at": expires.strftime(DATE_FORMAT)}
        if status == "fresh":
            result["value"] = recorded["value"]
        return result

    def reopen(self, build, as_of):
        checked_at = timestamp(as_of)
        saved = self.builds[build]
        links = self.snapshots[saved["snapshot"]]
        return {"build": build, "snapshot": saved["snapshot"],
                "evaluation": saved["evaluation"], "viewed_as_of": as_of,
                "links": {name: self._view_link(ref, checked_at) for name, ref in links.items()}}

    def preview(self, build, snapshot, link, candidate, as_of, trigger=None):
        """Return an explicit reevaluation preview over supplied local evidence."""
        as_of_time = timestamp(as_of)
        saved = self.builds[build]
        if trigger != "user_reevaluate":
            return {"outcome": "denied", "reason": "explicit_reevaluation_required"}
        if snapshot != saved["snapshot"]:
            return {"outcome": "denied", "reason": "snapshot_mismatch"}
        original_id = self.snapshots[snapshot].get(link)
        original_view = self._view_link(original_id, as_of_time)
        original = original_view["recorded"]
        candidate_view = self._view_link(candidate, as_of_time)
        replacement = candidate_view["recorded"]
        if original is None or replacement is None:
            return {"outcome": "denied", "reason": "exact_evidence_unavailable"}
        if identity(original) != identity(replacement):
            return {"outcome": "denied", "reason": "candidate_identity_mismatch"}

        notices = original_view["notices"]
        if notices and notices[-1]["replacement"] != candidate:
            return {"outcome": "denied", "reason": "active_replacement_required"}
        if original["kind"] == "pinned" and not notices:
            return {"outcome": "denied", "reason": "pinned_requires_correction"}
        if replacement["value_state"] != "provided":
            return {"outcome": "denied", "reason": "unresolved_evidence"}
        candidate_status = candidate_view["current"]["status"]
        if original["kind"] == "current":
            policy = self.policies.get(original["source"], {})
            if trigger not in policy.get("allowed_triggers", ()):
                return {"outcome": "denied", "reason": "source_trigger_unapproved"}
            if candidate_status != "fresh":
                return {"outcome": "denied", "reason": "candidate_not_current"}
            if timestamp(replacement["as_of"]) <= timestamp(original["as_of"]):
                return {"outcome": "denied", "reason": "candidate_not_newer"}

        return {"outcome": "preview", "build": build, "snapshot": snapshot,
                "saved_evaluation": saved["evaluation"], "link": link,
                "recorded": original, "proposed": replacement,
                "reevaluated_as_of": as_of}


def replay(scenario):
    catalog = Catalog(scenario)
    return {
        "synthetic_fixture": scenario["fixture"],
        "views": {name: catalog.reopen(**query) for name, query in scenario["views"].items()},
        "previews": {name: catalog.preview(**query) for name, query in scenario["previews"].items()},
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("scenario", type=Path)
    args = parser.parse_args()
    print(json.dumps(replay(json.loads(args.scenario.read_text(encoding="utf-8"))), sort_keys=True, indent=2))
