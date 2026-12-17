#!/usr/bin/env python3
"""Keep certificate and hostname checks on everywhere in shipped sources (part of #89).

`PolicyHttpsClient` in `core/src/main/kotlin/ai/pickyour/core/network/` uses the
platform's default certificate validation and hostname verification. Its only test seam
builds a trust manager from `TrustManagerFactory` over a `KeyStore` of anchors, so chain,
validity and hostname checks still run. `scripts/check_network_boundary.py` keeps network
primitives inside that package, but it does not look inside it. One hand-built trust
manager, a permissive hostname verifier or an "insecure" socket factory there, or a
network security config that trusts user-installed CAs, would turn off the checks the
whole transport relies on, and every test that only exercises a happy path would still
pass.

This guard looks everywhere, the transport package included:

- Kotlin, Java and `.kts` sources in `core/src/main` and `preview/src/main` are rejected
  when they name a trust manager type or its check methods, any hostname verifier, an
  insecure socket factory or trust strategy, a process-wide TLS default setter, or a
  WebView TLS error handler. `TrustManagerFactory` stays allowed: it builds the
  platform's checking trust manager and is what the test seam uses.
- XML in every non-test source set of every module is parsed. An `AndroidManifest.xml`
  whose `android:usesCleartextTraffic` is anything but `false` is rejected. A
  `<network-security-config>` is rejected when it permits cleartext, trusts
  user-installed CAs, overrides pins, or has `<debug-overrides>` (the preview is a
  debuggable build, so debug overrides would apply to it).

Comments and string literals are removed before matching, so prose that names a type is
allowed; code inside a `${...}` string template is still checked. Findings name only the
file, line and rule, never source text. An empty tree, a missing configured root, an
unscanned source set with code, or an unreadable file fails closed. Test source sets
(`test*`, `androidTest*`) are not shipped and are skipped.

This is a source check only. It does not inspect third-party libraries, reflection,
the platform trust store, a release build or a device, and it does not exercise a TLS
handshake. `PolicyHttpsClientTest` covers untrusted, wrong-name and cleartext failures.
"""

from __future__ import annotations

import argparse
import importlib.util
from pathlib import Path
import re
import sys
from xml.parsers import expat

ROOT = Path(__file__).resolve().parents[1]


def _sibling(name: str):
    """Load a sibling script by its own path, so `python -I` (no script dir on sys.path) works."""
    spec = importlib.util.spec_from_file_location(name, Path(__file__).resolve().with_name(f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# One comment/string stripper, source-root list and unscanned-module check, shared with the
# network boundary guard so the two can never disagree about what counts as shipped code.
_boundary = _sibling("check_network_boundary")
SOURCE_ROOTS = _boundary.SOURCE_ROOTS
root_problems = _boundary.root_problems
source_files = _boundary.source_files
strip_code = _boundary.strip_code
ANDROID = "{http://schemas.android.com/apk/res/android}"
TEST_SET_PREFIXES = ("test", "androidTest")

RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    # `\bTrustManager\b` does not match `TrustManagerFactory` or the `trustManagers`
    # property, which hand back the platform's checking trust managers.
    ("custom-trust-manager", re.compile(
        r"\b(?:X509(?:Extended)?)?TrustManager\b|"
        r"\bcheck(?:Server|Client)Trusted\b|\b(?:get)?[Aa]cceptedIssuers\b|"
        r"\bInsecureTrustManagerFactory\b|\bTrust(?:All|SelfSigned)Strategy\b")),
    ("hostname-verifier", re.compile(r"\b\w*[Hh]ostnameVerifier\b|\b\w*HOSTNAME_VERIFIER\b")),
    ("insecure-socket-factory", re.compile(
        r"\bgetInsecure\b|(?:\.|::)\s*insecure\b|\bsetTrustManagers\b")),
    ("process-tls-default", re.compile(
        r"\bSSLContext\s*\.\s*setDefault\b|\bsetDefaultSSLSocketFactory\b|"
        r"\bSecurity\s*\.\s*(?:insertProviderAt|addProvider|removeProvider|setProperty)\b")),
    ("tls-error-bypass", re.compile(r"\bonReceivedSslError\b|\bSslErrorHandler\b")),
)


def scan_text(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(strip_code(text).split("\n"), start=1):
        for rule, pattern in RULES:
            if pattern.search(line):
                findings.append((number, rule))
    return findings


def shipped_xml(root: Path) -> list[Path]:
    """Every XML file in a non-test source set of any module (`<module>/src/<set>/...`)."""
    files: list[Path] = []
    for base in sorted(root.glob("*/src/*")):
        if base.is_dir() and not base.name.startswith(TEST_SET_PREFIXES):
            files.extend(p for p in base.rglob("*.xml") if p.is_file())
    return sorted(files)


class XmlElement:
    """One parsed element. Names use ElementTree's `{namespace}local` form.

    A plain class rather than a dataclass, so sibling guards can load this module by path.
    """

    __slots__ = ("tag", "attrib", "line", "attribute_lines")

    def __init__(self, tag: str, attrib: dict[str, str], line: int,
                 attribute_lines: dict[tuple[bool, str], int]) -> None:
        self.tag = tag
        self.attrib = attrib
        self.line = line
        self.attribute_lines = attribute_lines

    def get(self, name: str) -> str | None:
        return self.attrib.get(name)

    def attribute_line(self, name: str) -> int:
        """The line of this element's own `name=`, falling back to its start tag's line."""
        key = (name.startswith("{"), name.rsplit("}", 1)[-1])
        return self.attribute_lines.get(key, self.line)


_TAG_NAME = re.compile(r"<\s*[^\s/>]+")
# XML start-tag attribute grammar: a quoted value can hold `>` or `name=`, so it is skipped whole.
_ATTRIBUTE = re.compile(r"""\s*([^\s=/>]+)\s*=\s*(?:"[^"]*"|'[^']*')""")


def xml_elements(text: str) -> list[XmlElement]:
    """Every element in document order, each with its own line and its attributes' lines.

    Findings must point at the occurrence that broke the rule, not the first element or
    attribute with the same name, so each element keeps the line of its own start tag and
    of each attribute written in it. Raises ValueError when the XML is malformed.
    """
    data = text.encode("utf-8")
    parser = expat.ParserCreate(namespace_separator="}")
    elements: list[XmlElement] = []

    def qualified(name: str) -> str:
        return "{" + name if "}" in name else name

    def start(name: str, attributes: dict[str, str]) -> None:
        begin = len(data[:parser.CurrentByteIndex].decode("utf-8", errors="replace"))
        line = text.count("\n", 0, begin) + 1
        lines: dict[tuple[bool, str], int] = {}
        tag = _TAG_NAME.match(text, begin)
        position = tag.end() if tag else begin
        while (match := _ATTRIBUTE.match(text, position)) is not None:
            raw = match.group(1)
            lines.setdefault((":" in raw, raw.rsplit(":", 1)[-1]), text.count("\n", 0, match.start(1)) + 1)
            position = match.end()
        elements.append(XmlElement(qualified(name), {qualified(k): v for k, v in attributes.items()},
                                   line, lines))

    parser.StartElementHandler = start
    try:
        parser.Parse(data, True)
    except expat.ExpatError:
        raise ValueError("malformed XML") from None
    if not elements:
        raise ValueError("no root element")
    return elements


def scan_xml(relative: str, text: str) -> list[str]:
    try:
        elements = xml_elements(text)
    except ValueError:
        return [f"{relative}: unreadable-xml"]
    problems: list[str] = []
    root = elements[0]
    if root.tag == "manifest":
        attribute = f"{ANDROID}usesCleartextTraffic"
        for element in elements:
            value = element.get(attribute)
            if value is not None and value != "false":
                problems.append(f"{relative}:{element.attribute_line(attribute)}: manifest-cleartext")
    elif root.tag == "network-security-config":
        for element in elements:
            cleartext = element.get("cleartextTrafficPermitted")
            if cleartext is not None and cleartext != "false":
                problems.append(f"{relative}:{element.attribute_line('cleartextTrafficPermitted')}: "
                                "nsc-cleartext")
            pins = element.get("overridePins")
            if pins is not None and pins != "false":
                problems.append(f"{relative}:{element.attribute_line('overridePins')}: "
                                "nsc-override-pins")
            if element.tag == "certificates" and element.get("src") == "user":
                problems.append(f"{relative}:{element.attribute_line('src')}: nsc-user-ca")
            if element.tag == "debug-overrides":
                problems.append(f"{relative}:{element.line}: nsc-debug-overrides")
    # dict.fromkeys keeps order and drops repeats of one finding on one line.
    return list(dict.fromkeys(problems))


def scan(root: Path) -> tuple[int, int, int, list[str]]:
    """Return (sources checked, XML files checked, network security configs, findings)."""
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
    configs = 0
    documents = shipped_xml(root)
    for path in documents:
        relative = path.relative_to(root).as_posix()
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-xml")
            continue
        if "<network-security-config" in text:
            configs += 1
        problems.extend(scan_xml(relative, text))
    return len(sources), len(documents), configs, problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    sources, documents, configs, problems = scan(args.root.resolve())
    if sources == 0 and not problems:
        print("certificate validation: no Core or Preview main sources found", file=sys.stderr)
        return 1
    if problems:
        print(f"certificate validation: {len(problems)} finding(s) in {sources} sources and "
              f"{documents} XML files", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"certificate validation: no trust or hostname bypass in {sources} Core and Preview "
          f"main sources (core/network included); {documents} shipped XML files checked, "
          f"{configs} network security config(s)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
