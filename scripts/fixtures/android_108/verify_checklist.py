"""Exercise the fictional Android #108 checklist with local standard-library checks."""

import json
import re
from copy import deepcopy
from datetime import date
from pathlib import Path
from typing import NamedTuple


ISSUE = "Pick-Your-AI/pick-your-ai-android#108"
ACCOUNT_CUTOFF = date(2023, 11, 13)
REQUIRED_TESTERS = 12
REQUIRED_DAYS = 14
QUALITY_SOURCES = ("prelaunch", "crash", "anr", "tester_feedback")
RECEIVING_ROLES = ("publisher_release", "quality", "security")


class Outcome(NamedTuple):
    gaps: tuple[str, ...]
    production_access: str


def record(value):
    return value if isinstance(value, dict) else {}


def fictional_ref(value):
    return (
        isinstance(value, str)
        and value.startswith("fictional:")
        and bool(value.removeprefix("fictional:").strip())
    )


def iso_day(value):
    if not isinstance(value, str):
        return None
    try:
        day = date.fromisoformat(value)
    except ValueError:
        return None
    return day if value == day.isoformat() else None


def identity(evidence):
    package = evidence.get("package")
    version = evidence.get("version_code")
    signer = evidence.get("play_signing_sha256")
    if (
        isinstance(package, str) and package.strip()
        and type(version) is int and version > 0
        and isinstance(signer, str) and re.fullmatch(r"[0-9a-fA-F]{64}", signer)
    ):
        return package, version, signer.lower()
    return None


def passed_receipt(evidence):
    return evidence.get("result") == "passed" and fictional_ref(evidence.get("receipt"))


def continuously_opted_in(intervals, start, end):
    qualifying = set()
    for interval in intervals if isinstance(intervals, list) else []:
        if not isinstance(interval, list) or len(interval) != 3:
            continue
        tester, raw_start, raw_end = interval
        since, until = iso_day(raw_start), iso_day(raw_end)
        if isinstance(tester, str) and tester.strip() and since and until:
            if since <= start and end <= until:
                qualifying.add(tester.strip())
    return len(qualifying)


def check_account_gate(checklist, gaps):
    account = record(checklist.get("account"))
    account_type = account.get("type")
    created_on = iso_day(account.get("created_on"))

    if account_type not in ("organization", "personal"):
        gaps.append("account.type")
    if not fictional_ref(account.get("identity_ref")):
        gaps.append("account.identity_ref")
    if account_type == "personal" and created_on is None:
        gaps.append("account.created_on")

    policy = record(checklist.get("policy"))
    baseline_applies = policy.get("baseline_applies")
    reviewed = fictional_ref(policy.get("review_ref")) and type(baseline_applies) is bool
    if not reviewed:
        gaps.append("policy.review")
    if (
        account_type not in ("organization", "personal")
        or (account_type == "personal" and created_on is None)
        or not reviewed
    ):
        return "undetermined"
    if account_type == "organization" or created_on <= ACCOUNT_CUTOFF or not baseline_applies:
        return "not_applicable"

    participation = record(checklist.get("participation"))
    if not fictional_ref(participation.get("receipt")):
        gaps.append("participation.receipt")
    start, end = iso_day(participation.get("window_start")), iso_day(participation.get("window_end"))
    if start is None or end is None or (end - start).days < REQUIRED_DAYS:
        gaps.append("participation.window")
    elif continuously_opted_in(participation.get("verified_intervals"), start, end) < REQUIRED_TESTERS:
        gaps.append("participation.continuous_testers")

    access = record(checklist.get("production_access"))
    applied = fictional_ref(access.get("application_ref"))
    if not applied:
        gaps.append("production_access.application")
    decision = access.get("decision")
    if decision not in ("approved", "denied") or not fictional_ref(access.get("decision_ref")):
        gaps.append("production_access.decision")
        return "pending" if applied and decision == "pending" else "undetermined"
    return decision if applied else "undetermined"


def check_quality(checklist, artifact_id, gaps):
    quality = record(checklist.get("quality"))
    if artifact_id and quality.get("artifact_id") != artifact_id:
        gaps.append("quality.artifact_id")
    evidence = record(quality.get("evidence"))
    for source in QUALITY_SOURCES:
        if not fictional_ref(evidence.get(source)):
            gaps.append(f"quality.{source}")

    findings = quality.get("findings")
    if not isinstance(findings, list):
        gaps.append("quality.findings")
        return
    for index, entry in enumerate(findings):
        finding = record(entry)
        blocking = finding.get("blocking")
        if type(blocking) is not bool or (
            blocking and (
                finding.get("disposition") not in ("resolved", "adjudicated")
                or not fictional_ref(finding.get("disposition_ref"))
            )
        ):
            gaps.append(f"quality.findings.{index}.disposition")


def evaluate(checklist):
    if checklist.get("classification") != "fictional" or checklist.get("issue") != ISSUE:
        return Outcome(("fixture.scope",), "undetermined")

    gaps = []
    scope = record(checklist.get("scope"))
    track = scope.get("track")
    if track not in ("internal", "closed"):
        gaps.append("scope.track")
    for key in ("approval_ref", "access_plan_ref", "device_policy_ref"):
        if not fictional_ref(scope.get(key)):
            gaps.append(f"scope.{key}")

    artifact = record(checklist.get("artifact"))
    artifact_id = artifact.get("id")
    approved_identity = identity(artifact)
    if not fictional_ref(artifact.get("handoff_91_ref")):
        gaps.append("artifact.handoff_91_ref")
    if not fictional_ref(artifact_id) or approved_identity is None:
        gaps.append("artifact.identity")

    delivery = record(checklist.get("delivery"))
    for action in ("install", "update"):
        observation = record(delivery.get(action))
        if not passed_receipt(observation):
            gaps.append(f"delivery.{action}.receipt")
            continue
        if observation.get("method") != "play_track" or observation.get("track") != track:
            gaps.append(f"delivery.{action}.track")
        if approved_identity is not None and identity(observation) != approved_identity:
            gaps.append(f"delivery.{action}.identity")

    scenarios = record(checklist.get("scenarios"))
    if artifact_id and scenarios.get("artifact_id") != artifact_id:
        gaps.append("scenarios.artifact_id")
    required = scenarios.get("required")
    results = record(scenarios.get("results"))
    if not isinstance(required, list) or not required or not all(
        isinstance(name, str) and name.strip() for name in required
    ):
        gaps.append("scenarios.plan")
    else:
        for name in required:
            if not passed_receipt(record(results.get(name))):
                gaps.append(f"scenarios.{name}")

    check_quality(checklist, artifact_id, gaps)

    receiving = record(checklist.get("receiving"))
    if artifact_id and receiving.get("artifact_id") != artifact_id:
        gaps.append("receiving.artifact_id")
    for role in RECEIVING_ROLES:
        if not fictional_ref(receiving.get(role)):
            gaps.append(f"receiving.{role}")

    access = check_account_gate(checklist, gaps)
    return Outcome(tuple(gaps), access)


def cases(fixture):
    def positive(name, changes, access="approved"):
        return name, "positive", changes, Outcome((), access)

    def negative(name, changes, gap, access="approved"):
        gaps = (gap,) if gap else ()
        return name, "negative", changes, Outcome(gaps, access)

    no_test_gate = {"participation": None, "production_access": None}
    internal_track = {
        "scope.track": "internal",
        "delivery.install.track": "internal",
        "delivery.update.track": "internal",
    }
    findings = fixture["quality"]["findings"]
    intervals = fixture["participation"]["verified_intervals"]
    rotated = intervals[:-1] + [
        ["fixture-12", "2026-11-20", "2026-11-27"],
        ["fixture-13", "2026-11-27", "2026-12-04"],
    ]

    return [
        positive("newer personal account at 12 testers for 14 days", {}),
        positive("personal account created on the cutoff date", {
            **no_test_gate, "account.created_on": "2023-11-13",
        }, "not_applicable"),
        positive("organization account and internal track", {
            **no_test_gate, **internal_track, "account.type": "organization",
            "account.created_on": None,
        }, "not_applicable"),
        positive("newer personal account with documented policy exemption", {
            **no_test_gate, "policy.baseline_applies": False,
        }, "not_applicable"),
        positive("recorded adjudication of a blocking finding", {
            "quality.findings": [
                {**findings[0], "disposition": "adjudicated",
                 "disposition_ref": "fictional:accepted-blocker-disposition"},
                findings[1],
            ],
        }),
        positive("reviewed quality sources with zero findings", {"quality.findings": []}),
        negative("unmarked fixture", {"classification": "unknown"}, "fixture.scope", "undetermined"),
        negative("missing signed prerequisite", {"artifact.handoff_91_ref": None}, "artifact.handoff_91_ref"),
        negative("incomplete approved identity", {"artifact.play_signing_sha256": None}, "artifact.identity"),
        negative("unapproved scope", {"scope.approval_ref": None}, "scope.approval_ref"),
        negative("missing tester access plan", {"scope.access_plan_ref": None}, "scope.access_plan_ref"),
        negative("missing device policy", {"scope.device_policy_ref": None}, "scope.device_policy_ref"),
        negative("non-testing track", {
            "scope.track": "production", "delivery.install.track": "production",
            "delivery.update.track": "production",
        }, "scope.track"),
        negative("sideloaded observation", {"delivery.install.method": "sideload"}, "delivery.install.track"),
        negative("incorrect delivery track", {"delivery.update.track": "internal"}, "delivery.update.track"),
        negative("different installed package", {"delivery.install.package": "com.example.other"}, "delivery.install.identity"),
        negative("wrong update version", {"delivery.update.version_code": 41}, "delivery.update.identity"),
        negative("different delivery signing identity", {
            "delivery.install.play_signing_sha256": "2" * 64,
        }, "delivery.install.identity"),
        negative("missing update receipt", {"delivery.update": None}, "delivery.update.receipt"),
        negative("empty accepted scenario list", {"scenarios.required": []}, "scenarios.plan"),
        negative("passed receipts from a different candidate", {
            "scenarios.artifact_id": "fictional:previous-candidate",
        }, "scenarios.artifact_id"),
        negative("failed accepted scenario", {
            "scenarios.results.update-retains-state.result": "failed",
        }, "scenarios.update-retains-state"),
        *[
            negative(f"missing {source} evidence", {f"quality.evidence.{source}": None}, f"quality.{source}")
            for source in QUALITY_SOURCES
        ],
        negative("quality review from a different candidate", {
            "quality.artifact_id": "fictional:previous-candidate",
        }, "quality.artifact_id"),
        negative("missing findings record", {"quality.findings": None}, "quality.findings"),
        negative("open blocking finding", {
            "quality.findings": [{**findings[0], "disposition": "open"}, findings[1]],
        }, "quality.findings.0.disposition"),
        negative("adjudication without a decision receipt", {
            "quality.findings": [
                {**findings[0], "disposition": "adjudicated", "disposition_ref": None}, findings[1],
            ],
        }, "quality.findings.0.disposition"),
        negative("sign-off on a different candidate", {
            "receiving.artifact_id": "fictional:previous-candidate",
        }, "receiving.artifact_id"),
        *[
            negative(f"missing {role} sign-off", {f"receiving.{role}": None}, f"receiving.{role}")
            for role in RECEIVING_ROLES
        ],
        negative("unknown publisher account type", {"account.type": None}, "account.type", "undetermined"),
        negative("missing publisher identity", {"account.identity_ref": None}, "account.identity_ref"),
        negative("missing personal-account creation date", {
            "account.created_on": None,
        }, "account.created_on", "undetermined"),
        negative("policy applicability unconfirmed", {
            "policy.baseline_applies": None,
        }, "policy.review", "undetermined"),
        negative("missing policy review evidence", {
            "policy.review_ref": None,
        }, "policy.review", "undetermined"),
        negative("missing continuous participation receipt", {
            "participation.receipt": None,
        }, "participation.receipt"),
        negative("only 11 continuous testers", {
            "participation.verified_intervals": intervals[:-1],
        }, "participation.continuous_testers"),
        negative("duplicate tester rows cannot meet the threshold", {
            "participation.verified_intervals": intervals[:-1] + [intervals[0]],
        }, "participation.continuous_testers"),
        negative("whitespace variants cannot count as distinct testers", {
            "participation.verified_intervals": intervals[:-1] + [[intervals[0][0] + " ", *intervals[0][1:]]],
        }, "participation.continuous_testers"),
        negative("rotating opt-ins with 12 each day and only 11 continuous", {
            "participation.verified_intervals": rotated,
        }, "participation.continuous_testers"),
        negative("only 13 days in the cohort window", {
            "participation.window_end": "2026-12-03",
        }, "participation.window"),
        negative("missing application despite qualifying testers", {
            "production_access.application_ref": None,
        }, "production_access.application", "undetermined"),
        negative("pending application despite qualifying testers", {
            "production_access.decision": "pending", "production_access.decision_ref": None,
        }, "production_access.decision", "pending"),
        negative("approval claim without a decision receipt", {
            "production_access.decision_ref": None,
        }, "production_access.decision", "undetermined"),
        negative("explicit denial recorded separately from evidence gaps", {
            "production_access.decision": "denied", "production_access.decision_ref": "fictional:denied",
        }, None, "denied"),
    ]


def verify(fixture):
    counts = {"positive": 0, "negative": 0, "failed": 0}
    for name, category, changes, expected in cases(fixture):
        candidate = deepcopy(fixture)
        for key, value in changes.items():
            group = candidate
            *parents, leaf = key.split(".")
            for parent in parents:
                group = group[parent]
            group[leaf] = value
        observed = evaluate(candidate)
        if observed == expected:
            counts[category] += 1
            print(f"PASS {category} | {name}")
        else:
            counts["failed"] += 1
            print(f"FAIL {category} | {name} | expected {expected!r} | observed {observed!r}")
    print(json.dumps({"passed": counts["positive"] + counts["negative"], **counts}, sort_keys=True))
    return 1 if counts["failed"] else 0


if __name__ == "__main__":
    fixture = json.loads(Path(__file__).with_name("checklist-fixture.json").read_text(encoding="utf-8"))
    raise SystemExit(verify(fixture))
