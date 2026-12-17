#!/usr/bin/env python3
"""Prove seeded build secrets and runner metadata stay out of the packaged preview APK (part of #89).

Android #89 asks that an inspection of the shipped artifact, built "with seeded secrets
and private build metadata", find no embedded service credentials. The source guards
(`check_signing_material.py`, `check_secrets.py`) look at where a secret could be wired
into the build; this check looks at what actually came out of it.

The preview job runs it in two steps:

1. `seed`, before Gradle runs, makes three fresh random canary credentials and puts each
   where a developer or CI usually keeps real ones:
   - `PYAI_SEEDED_SERVICE_TOKEN`, a plain environment variable that a build script could
     read with `System.getenv` or `providers.environmentVariable`;
   - `ORG_GRADLE_PROJECT_pyaiSeededApiKey`, which Gradle turns into the project
     property `pyaiSeededApiKey` that `providers.gradleProperty` or `-P` code would see;
   - `pyaiSeededSigningPassword` in the Gradle user home's `gradle.properties`, the
     usual place for signing passwords (its value is also exported as
     `PYAI_SEEDED_SIGNING_PASSWORD` so the second step can find it).
   The values go to `$GITHUB_ENV` and are masked in the job log. They are fake and are
   made again for every run, so nothing here is a real credential.
2. `inspect`, after `:preview:assembleDebug`, reads every entry of the unsigned debug
   APK (decompressed, plus one level of any archive packed inside it, plus the raw APK
   bytes) and fails if any canary's random part appears in UTF-8, UTF-16LE or UTF-16BE,
   in lower or upper case. It also fails if the runner's home directory, workspace path,
   temporary directory or host name appears, since a build path or machine name in an
   APK tells anyone who unzips it about the build machine.

`inspect` fails closed when a canary is missing or malformed, when the Gradle user
home no longer carries the seeded property, or when the APK is older than the seed, so
a removed seed step, or one moved after the build, can't turn the check into a silent
pass. `test_android_packaged_secrets.py` also pins the wiring in `core.yml`: one seed
step before every Gradle build of the preview, one inspection of the exact APK the job
hands off, with no Gradle run after the inspection. Findings name only the seed kind
and the APK entry, as an index when the entry name is unusual or itself carries a seed
or path; no canary, path or other APK text is ever printed.

What this does not prove: the preview has no release variant (release is disabled in
`preview/build.gradle.kts`), so this is the packaged debug preview, not a signed release.
It does not run the app, inspect a device backup, or look for secret values that were
never seeded (the pinned scanner in `check_secrets.py` covers committed history).
"""

from __future__ import annotations

import argparse
import io
import os
from pathlib import Path
import re
import secrets
import socket
import sys
from typing import NamedTuple
import zipfile

ROOT = Path(__file__).resolve().parents[1]
APK_PATH = "preview/build/outputs/apk/debug/preview-debug-unsigned.apk"
GRADLE_HOME_PROPERTY = "pyaiSeededSigningPassword"


class Seed(NamedTuple):
    kind: str
    variable: str
    prefix: str


SEEDS = (
    Seed("seeded-environment-variable", "PYAI_SEEDED_SERVICE_TOKEN", "pyaiservicetoken"),
    Seed("seeded-gradle-project-property", "ORG_GRADLE_PROJECT_pyaiSeededApiKey", "pyaiapikey"),
    Seed("seeded-gradle-user-home-property", "PYAI_SEEDED_SIGNING_PASSWORD", "pyaisigningpassword"),
)
CANARY = re.compile(r"(?P<prefix>[a-z]+)-(?P<random>[0-9a-f]{32})")

MAX_APK_BYTES = 256 * 1024 * 1024
MAX_ENTRIES = 20_000
MAX_ENTRY_BYTES = 128 * 1024 * 1024
MAX_TOTAL_BYTES = 1024 * 1024 * 1024
SAFE_ENTRY_NAME = re.compile(r"[A-Za-z0-9._/$-]{1,200}")
MIN_HOST_NAME = 8
MIN_PATH = 6
# Names any app may contain for its own reasons; they say nothing about the build machine.
GENERIC_HOST_NAMES = frozenset({"localhost", "localhost.localdomain", "localdomain"})


class InspectionFailure(ValueError):
    """Carries a fixed diagnostic code; never a canary, a path or APK text."""


def require(condition: bool, code: str) -> None:
    if not condition:
        raise InspectionFailure(code)


def make_canary(seed: Seed) -> str:
    return f"{seed.prefix}-{secrets.token_hex(16)}"


def gradle_user_home(environment: dict[str, str]) -> Path:
    configured = environment.get("GRADLE_USER_HOME")
    if configured:
        return Path(configured)
    require(bool(environment.get("HOME")), "GRADLE_USER_HOME_UNKNOWN")
    return Path(environment["HOME"]) / ".gradle"


def seed(github_env: Path, gradle_home: Path) -> list[str]:
    """Write fresh canaries; return the masking commands for the job log."""
    values = {item.variable: make_canary(item) for item in SEEDS}
    properties = gradle_home / "gradle.properties"
    existing = properties.read_text(encoding="utf-8") if properties.is_file() else ""
    require(GRADLE_HOME_PROPERTY not in existing, "SEED_ALREADY_PRESENT")
    gradle_home.mkdir(parents=True, exist_ok=True)
    with properties.open("a", encoding="utf-8") as output:
        if existing and not existing.endswith("\n"):
            output.write("\n")
        output.write(f"{GRADLE_HOME_PROPERTY}={values['PYAI_SEEDED_SIGNING_PASSWORD']}\n")
    with github_env.open("a", encoding="utf-8") as output:
        for variable, value in values.items():
            output.write(f"{variable}={value}\n")
    return [f"::add-mask::{value}" for value in values.values()]


def seeded_values(environment: dict[str, str], gradle_home: Path) -> dict[str, str]:
    """Admit exactly the seeded canaries; return random part -> seed kind."""
    found: dict[str, str] = {}
    for item in SEEDS:
        value = environment.get(item.variable, "")
        match = CANARY.fullmatch(value)
        require(match is not None and match["prefix"] == item.prefix, "SEED_MISSING_OR_MALFORMED")
        found[match["random"]] = item.kind
    require(len(found) == len(SEEDS), "SEED_NOT_UNIQUE")
    properties = gradle_home / "gradle.properties"
    require(properties.is_file(), "SEED_GRADLE_HOME_MISSING")
    lines = properties.read_text(encoding="utf-8").splitlines()
    expected = f"{GRADLE_HOME_PROPERTY}={environment['PYAI_SEEDED_SIGNING_PASSWORD']}"
    require(lines.count(expected) == 1, "SEED_GRADLE_HOME_MISSING")
    return found


def require_built_after_seed(apk: Path, gradle_home: Path) -> None:
    """Fail when the APK was written before the seed, as when the seed step moved after the build."""
    require(apk.is_file() and not apk.is_symlink(), "APK_NOT_REGULAR")
    properties = gradle_home / "gradle.properties"
    require(apk.stat().st_mtime_ns >= properties.stat().st_mtime_ns, "APK_PREDATES_SEED")


def metadata_values(environment: dict[str, str], host_name: str) -> tuple[dict[str, str], list[str]]:
    """Return text -> kind for build-machine metadata, and the kinds skipped as too short."""
    found: dict[str, str] = {}
    skipped: list[str] = []
    for variable, kind in (("HOME", "runner-home-path"), ("GITHUB_WORKSPACE", "runner-workspace-path"),
                           ("RUNNER_TEMP", "runner-temporary-path")):
        value = environment.get(variable, "").rstrip("/")
        if value.startswith("/") and len(value) >= MIN_PATH:
            found[value] = kind
        else:
            skipped.append(kind)
    if len(host_name) >= MIN_HOST_NAME and host_name.lower() not in GENERIC_HOST_NAMES:
        found[host_name] = "runner-host-name"
    else:
        skipped.append("runner-host-name")
    return found, skipped


def needles(values: dict[str, str]) -> list[tuple[bytes, str]]:
    result: list[tuple[bytes, str]] = []
    for text, kind in values.items():
        for variant in {text, text.lower(), text.upper()}:
            for encoding in ("utf-8", "utf-16-le", "utf-16-be"):
                result.append((variant.encode(encoding), kind))
    return result


def entry_label(index: int, name: str, parent: str | None = None) -> str:
    own = name if SAFE_ENTRY_NAME.fullmatch(name) and ".." not in name else f"entry #{index}"
    return f"{parent} > {own}" if parent else own


def matches(data: bytes, search: list[tuple[bytes, str]]) -> set[str]:
    return {kind for needle, kind in search if needle in data}


def scan_archive(data: bytes, search: list[tuple[bytes, str]], *, nested: bool,
                 parent: str | None = None, budget: list[int] | None = None) -> tuple[list[tuple[str, str]], int]:
    budget = budget if budget is not None else [MAX_TOTAL_BYTES]
    findings: list[tuple[str, str]] = []
    count = 0
    try:
        archive = zipfile.ZipFile(io.BytesIO(data))
        entries = archive.infolist()
    except (zipfile.BadZipFile, OSError, ValueError):
        raise InspectionFailure("ARCHIVE_UNREADABLE") from None
    require(len(entries) <= MAX_ENTRIES, "ARCHIVE_ENTRY_LIMIT")
    for index, info in enumerate(entries):
        name_kinds = matches(info.filename.encode("utf-8", "surrogatepass"), search)
        # A name that carries a seed or a path is never printed, even in the safe charset.
        label = entry_label(index, "" if name_kinds else info.filename, parent)
        if info.is_dir():
            for kind in sorted(name_kinds):
                findings.append((label + " (name)", kind))
            continue
        require(info.file_size <= MAX_ENTRY_BYTES, "ARCHIVE_ENTRY_SIZE_LIMIT")
        budget[0] -= info.file_size
        require(budget[0] >= 0, "ARCHIVE_TOTAL_SIZE_LIMIT")
        try:
            content = archive.read(info)
        except (zipfile.BadZipFile, OSError, ValueError, RuntimeError, NotImplementedError):
            raise InspectionFailure("ARCHIVE_ENTRY_UNREADABLE") from None
        count += 1
        for kind in sorted(name_kinds):
            findings.append((label + " (name)", kind))
        for kind in sorted(matches(content, search)):
            findings.append((label, kind))
        if nested and content[:4] == b"PK\x03\x04":
            inner, inner_count = scan_archive(content, search, nested=False, parent=label, budget=budget)
            findings.extend(inner)
            count += inner_count
    return findings, count


def inspect(apk: Path, seeded: dict[str, str], metadata: dict[str, str]) -> tuple[list[tuple[str, str]], int]:
    require(apk.is_file() and not apk.is_symlink(), "APK_NOT_REGULAR")
    require(apk.stat().st_size <= MAX_APK_BYTES, "APK_SIZE_LIMIT")
    data = apk.read_bytes()
    search = needles(seeded) + needles(metadata)
    findings = [("raw APK bytes", kind) for kind in sorted(matches(data, search))]
    entries, count = scan_archive(data, search, nested=True)
    require(count > 0, "APK_EMPTY")
    return findings + entries, count


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    seed_command = commands.add_parser("seed", help="write fresh canaries before the build")
    seed_command.add_argument("--github-env", type=Path, required=True)
    inspect_command = commands.add_parser("inspect", help="inspect the packaged APK after the build")
    inspect_command.add_argument("--apk", type=Path, default=ROOT / APK_PATH)
    arguments = parser.parse_args(argv)
    environment = dict(os.environ)
    try:
        gradle_home = gradle_user_home(environment)
        if arguments.command == "seed":
            for line in seed(arguments.github_env, gradle_home):
                print(line)
            print(f"Seeded {len(SEEDS)} fresh canary credentials for the packaged preview build.")
            return 0
        seeded = seeded_values(environment, gradle_home)
        require_built_after_seed(arguments.apk, gradle_home)
        metadata, skipped = metadata_values(environment, socket.gethostname())
        findings, count = inspect(arguments.apk, seeded, metadata)
    except InspectionFailure as failure:
        print(f"Packaged secret inspection failed: {failure}", file=sys.stderr)
        return 1
    if findings:
        for where, kind in findings:
            print(f"{where}: {kind} found in the packaged preview", file=sys.stderr)
        print(f"{len(findings)} seeded secret or build-metadata finding(s) in the packaged preview.",
              file=sys.stderr)
        return 1
    note = f"; skipped as too short to search: {', '.join(skipped)}" if skipped else ""
    print(f"Inspected {count} packaged entries for {len(seeded)} seeded canaries and "
          f"{len(metadata)} build-metadata values: none found{note}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
