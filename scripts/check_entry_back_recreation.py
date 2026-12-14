#!/usr/bin/env python3
"""Require the one simulated Activity result supporting the lifecycle matrix row."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

CLASS = "ai.pickyour.android.preview.IncomingBackRecreationTest"
CASE = "unsupportedWarmEntryAndRecreationRetireOldBackChoiceWithoutWritingPendingInput"


def check(path: Path) -> None:
    suite = ET.parse(path).getroot()
    cases = suite.findall("testcase")
    if (suite.tag != "testsuite" or suite.get("name") != CLASS
            or suite.get("tests") != "1" or len(cases) != 1
            or any(suite.get(k) != "0" for k in ("failures", "errors", "skipped"))):
        raise ValueError("Expected one successful entry and Back recreation suite")
    case = cases[0]
    if case.get("classname") != CLASS or case.get("name") != CASE or list(case):
        raise ValueError("Missing, foreign or unsuccessful entry and Back recreation case")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Usage: check_entry_back_recreation.py JUNIT_XML")
    check(Path(sys.argv[1]))
    print("Verified SDK 28 simulated Activity fixture; no installed or physical result implied")
