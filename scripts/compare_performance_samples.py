#!/usr/bin/env python3
"""Compare two declared timing samples; this does not validate their provenance."""
import argparse
import json
import math
from decimal import Decimal, InvalidOperation
from pathlib import Path

IDENTITY = ("journey", "dataset", "device", "os_build", "configuration", "mode", "unit")


def compare(packet):
    if not isinstance(packet, dict) or set(packet) != {"baseline", "candidate", "max_p95_increase"}:
        raise ValueError("expected baseline, candidate and max_p95_increase")
    groups = []
    for name in ("baseline", "candidate"):
        group = packet[name]
        if not isinstance(group, dict) or set(group) != set(IDENTITY) | {"samples"}:
            raise ValueError(f"{name}: invalid fields")
        if any(not isinstance(group[k], str) or not group[k].strip() for k in IDENTITY):
            raise ValueError(f"{name}: identity fields must be nonblank strings")
        samples = group["samples"]
        if not isinstance(samples, list) or len(samples) < 30:
            raise ValueError(f"{name}: at least 30 samples required")
        groups.append(sorted(number(x) for x in samples))
    if any(packet["baseline"][k] != packet["candidate"][k] for k in IDENTITY):
        raise ValueError("workload and environment identities must match")
    threshold = number(packet["max_p95_increase"])
    baseline, candidate = (v[math.ceil(len(v) * 0.95) - 1] for v in groups)
    delta = candidate - baseline
    return {"baseline_p95": str(baseline), "candidate_p95": str(candidate),
            "p95_increase": str(delta), "max_p95_increase": str(threshold),
            "regression": delta > threshold}


def number(value):
    if isinstance(value, bool) or not isinstance(value, (int, float, Decimal)):
        raise ValueError("timings and threshold must be numbers")
    try:
        n = Decimal(str(value))
    except InvalidOperation as exc:
        raise ValueError("invalid number") from exc
    if not n.is_finite() or n < 0 or n > Decimal("1e12") or n.as_tuple().exponent < -6:
        raise ValueError("numbers must be between 0 and 1e12 with at most six decimal places")
    return n


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packet", type=Path)
    args = parser.parse_args()
    try:
        result = compare(json.loads(args.packet.read_text(), parse_float=Decimal))
    except (OSError, ValueError) as exc:
        parser.exit(2, f"invalid packet: {exc}\n")
    print(json.dumps(result, indent=2))
    return 1 if result["regression"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
