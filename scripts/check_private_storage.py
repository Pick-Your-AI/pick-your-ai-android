#!/usr/bin/env python3
"""Keep app data in the app's private storage (part of #89).

The preview keeps drafts, retained catalog snapshots and the active draft under the
app's own `filesDir` and `noBackupFilesDir`, and its manifest turns backup off with a
`data-extraction-rules` file that excludes every domain. `scripts/check_preview_policy.py`
proves that for the packaged preview APK, but only in the preview job and only for the
files that end up in that one APK. One world-readable mode, one write to shared or
external storage, one changed file permission, one `file://` URI handed to another app,
or one backup `<include>` would move private workload content where other apps, other
users of the device or a cloud backup can read it, and every happy-path test would still
pass.

This guard checks the source before anything is built:

- Kotlin, Java and `.kts` sources in `core/src/main` and `preview/src/main` are rejected
  when they use a world-readable, world-writeable or multi-process file or preferences
  mode, reach shared or external storage (external files, cache, media or OBB
  directories, the public external storage directories, `MediaStore`), change file
  permissions at all (`setReadable`/`setWritable`/`setExecutable`, POSIX permission sets,
  `chmod`, `fchmod`; private files keep the platform's owner-only mode), or turn an app file into a URI for another app (`FileProvider`,
  `getUriForFile`, `Uri.fromFile`). The Storage Access Framework stays allowed: there
  the user picks the destination and no storage permission is needed.
- XML in every non-test source set of every module is parsed. A manifest is rejected
  when it requests legacy external storage, declares a `sharedUserId`, asks for a
  storage or media permission (one stripped with `tools:node="remove"` is allowed), or
  sets `android:allowBackup` to anything but `false`. Because the platform default is
  `true`, a `<module>/src/main` manifest with an `<application>` must set it to `false`
  itself, and must also set `android:dataExtractionRules`, since `allowBackup="false"`
  does not stop device-to-device transfer for apps that target Android 12 or later. A `<paths>` file is rejected when it shares external, cache-external, media or
  root paths. A `<data-extraction-rules>` or `<full-backup-content>` file is rejected
  when it has any `<include>`, when it or one of its backup modes excludes nothing, or
  when a `<data-extraction-rules>` file leaves out `<cloud-backup>` or `<device-transfer>`,
  since the platform fully enables a missing mode and such a mode backs up everything it
  can reach.

Comments and string literals are removed before matching, so prose that names an API is
allowed; code inside a `${...}` string template is still checked. Findings name only the
file, line and rule, never source text. An empty tree, a missing configured root, an
unscanned source set with code, or an unreadable file fails closed. Test source sets
(`test*`, `androidTest*`) are not shipped and are skipped.

This is a source check only. It does not inspect third-party libraries, reflection,
paths built from strings, a release build, a device or a real backup and restore.
"""

from __future__ import annotations

import argparse
import importlib.util
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


def _sibling(name: str):
    """Load a sibling script by its own path, so `python -I` (no script dir on sys.path) works."""
    spec = importlib.util.spec_from_file_location(name, Path(__file__).resolve().with_name(f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# Shared with the network boundary and certificate guards, so all three agree on what counts
# as shipped code and shipped XML, and every XML finding names the line that broke the rule.
_boundary = _sibling("check_network_boundary")
_certificates = _sibling("check_certificate_validation")
root_problems = _boundary.root_problems
source_files = _boundary.source_files
strip_code = _boundary.strip_code
shipped_xml = _certificates.shipped_xml
xml_elements = _certificates.xml_elements
ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"

RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("world-accessible-mode", re.compile(
        r"\bMODE_WORLD_(?:READABLE|WRITEABLE|WRITABLE)\b|\bMODE_MULTI_PROCESS\b")),
    ("shared-storage", re.compile(
        r"\bget(?:External(?:FilesDirs?|CacheDirs?|MediaDirs|StorageDirectory|"
        r"StoragePublicDirectory|StorageState)|ObbDirs?)\b|"
        r"\bexternal(?:FilesDirs?|CacheDirs?|MediaDirs)\b|\bobbDirs?\b|\bMediaStore\b|"
        r"\bDIRECTORY_(?:DOWNLOADS|DOCUMENTS|PICTURES|DCIM|MUSIC|MOVIES|PODCASTS|RINGTONES|"
        r"ALARMS|NOTIFICATIONS|AUDIOBOOKS|RECORDINGS|SCREENSHOTS)\b")),
    ("file-permission-change", re.compile(
        r"\bset(?:Readable|Writable|Executable)\s*\(|\bsetPosixFilePermissions\b|"
        r"\bPosixFilePermissions?\b|\b[fl]?chmod(?:at)?\b")),
    ("file-uri-share", re.compile(
        r"\bFileProvider\b|\bgetUriForFile\b|\bUri\s*\.\s*fromFile\b|::\s*fromFile\b")),
)

STORAGE_PERMISSIONS = frozenset(f"android.permission.{name}" for name in (
    "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
    "MANAGE_MEDIA", "ACCESS_MEDIA_LOCATION", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO",
    "READ_MEDIA_AUDIO", "READ_MEDIA_VISUAL_USER_SELECTED"))
PERMISSION_TAGS = frozenset({"uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"})
SHARED_PATHS = frozenset({"external-path", "external-files-path", "external-cache-path",
                          "external-media-path", "root-path"})
BACKUP_ROOTS = frozenset({"data-extraction-rules", "full-backup-content"})
REQUIRED_SECTIONS = ("cloud-backup", "device-transfer")
# A backup mode that is present with no <exclude> backs up everything it can reach.
BACKUP_SECTIONS = frozenset({"cloud-backup", "device-transfer", "cross-platform-transfer"})
# Manifest merger markers that strip an element, the standard way to drop a permission a library asks for.
REMOVED = frozenset({"remove", "removeAll"})


def scan_text(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(strip_code(text).split("\n"), start=1):
        for rule, pattern in RULES:
            if pattern.search(line):
                findings.append((number, rule))
    return findings


MAIN_MANIFEST = re.compile(r"[^/]+/src/main/AndroidManifest\.xml")


def _has_exclude(section: ET.Element) -> bool:
    """Whether a backup section has a direct <exclude> child."""
    return any(child.tag == "exclude" for child in section)


def scan_xml(relative: str, text: str) -> list[str]:
    try:
        elements = xml_elements(text)
    except ValueError:
        return [f"{relative}: unreadable-xml"]
    problems: list[str] = []
    root = elements[0]
    if root.tag == "manifest":
        for element in elements:
            for name in ("requestLegacyExternalStorage", "preserveLegacyExternalStorage"):
                value = element.get(f"{ANDROID}{name}")
                if value is not None and value != "false":
                    problems.append(f"{relative}:{element.attribute_line(ANDROID + name)}: "
                                    "manifest-legacy-storage")
            if element.get(f"{ANDROID}sharedUserId") is not None:
                problems.append(f"{relative}:{element.attribute_line(ANDROID + 'sharedUserId')}: "
                                "manifest-shared-user-id")
            if (element.tag in PERMISSION_TAGS and element.get(f"{ANDROID}name") in STORAGE_PERMISSIONS
                    and element.get(f"{TOOLS}node") not in REMOVED):
                problems.append(f"{relative}:{element.attribute_line(ANDROID + 'name')}: "
                                "manifest-storage-permission")
            backup = element.get(f"{ANDROID}allowBackup")
            if element.tag == "application" and backup is not None and backup != "false":
                problems.append(f"{relative}:{element.attribute_line(ANDROID + 'allowBackup')}: "
                                "manifest-backup")
            # The platform default is true, so a main manifest's <application> must say false itself.
            if element.tag == "application" and backup is None and MAIN_MANIFEST.fullmatch(relative):
                problems.append(f"{relative}:{element.line}: manifest-backup")
            # allowBackup="false" does not stop device-to-device transfer for apps that target
            # Android 12 or later, so a main manifest must also point at its own rules file.
            if (element.tag == "application" and MAIN_MANIFEST.fullmatch(relative)
                    and not element.get(f"{ANDROID}dataExtractionRules")):
                problems.append(f"{relative}:{element.line}: manifest-data-extraction-rules")
    elif root.tag == "paths":
        for element in elements[1:]:
            if element.tag in SHARED_PATHS:
                problems.append(f"{relative}:{element.line}: shared-file-provider-path")
    elif root.tag in BACKUP_ROOTS:
        for element in elements[1:]:
            if element.tag == "include":
                problems.append(f"{relative}:{element.line}: backup-include")
        try:
            tree_root = ET.fromstring(text.encode("utf-8"))
            lines = dict(zip(tree_root.iter(), (element.line for element in elements), strict=True))
        except (ET.ParseError, ValueError):
            return [f"{relative}: unreadable-xml"]
        if root.tag == "full-backup-content":
            sections = [tree_root]
        else:
            top_sections = [child for child in tree_root if child.tag in BACKUP_SECTIONS]
            # The platform fully enables a mode that has no section, so a rules file must name both
            # cloud backup and device transfer. Its cross-platform-transfer default is not documented.
            present = {section.tag for section in top_sections}
            for required in REQUIRED_SECTIONS:
                if required not in present:
                    problems.append(f"{relative}:{root.line}: backup-without-exclude")
            sections = [node for node in tree_root.iter()
                        if node is not tree_root and node.tag in BACKUP_SECTIONS]
        for section in sections:
            if not _has_exclude(section):
                problems.append(f"{relative}:{lines[section]}: backup-without-exclude")
    # dict.fromkeys keeps order and drops repeats of one finding on one line.
    return list(dict.fromkeys(problems))


def scan(root: Path) -> tuple[int, int, int, list[str]]:
    """Return (sources checked, XML files checked, backup rule files, findings)."""
    problems: list[str] = root_problems(root)
    sources = source_files(root)
    for path in sources:
        relative = path.relative_to(root).as_posix()
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-source")
            continue
        for number, rule in scan_text(text):
            problems.append(f"{relative}:{number}: {rule}")
    backups = 0
    documents = shipped_xml(root)
    for path in documents:
        relative = path.relative_to(root).as_posix()
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-xml")
            continue
        if any(f"<{name}" in text for name in BACKUP_ROOTS):
            backups += 1
        problems.extend(scan_xml(relative, text))
    return len(sources), len(documents), backups, problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    sources, documents, backups, problems = scan(args.root.resolve())
    if sources == 0 and not problems:
        print("private storage: no Core or Preview main sources found", file=sys.stderr)
        return 1
    if problems:
        print(f"private storage: {len(problems)} finding(s) in {sources} sources and "
              f"{documents} XML files", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"private storage: no shared storage, world-readable modes, permission changes or "
          f"file URIs in {sources} Core and Preview main sources; {documents} shipped XML files "
          f"checked, {backups} backup rule file(s) with no include")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
