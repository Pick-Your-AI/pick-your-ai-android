#!/usr/bin/env python3
"""Keep signing keys and privileged credentials out of source and APK configuration (part of #57).

Android #57 asks that signing keys and privileged credentials stay outside source and
APK configuration. Today the preview is an unsigned debug build with no signing config,
no flavor and one non-secret `PYAI_ENVIRONMENT` BuildConfig field
(docs/ENVIRONMENT_CONFIGURATION.md). This guard keeps that true when release or real
environments arrive, by rejecting:

- key-material-file: a tracked keystore or key file (`.jks`, `.keystore`, `.bks`,
  `.p12`, `.pfx`, `.pk8`, `.p8`, `key.properties`, `keystore.properties`,
  `signing.properties`, `local.properties`), or any tracked file that starts with the
  JKS or JCEKS magic bytes whatever its name.
- literal-signing-value: a Gradle script that gives `storePassword`, `keyPassword`,
  `keyAlias` or `storeFile` a quoted literal (including `storeFile = file("...")`).
  Read them from the CI environment or an untracked file at build time instead.
- injected-signing-property: `android.injected.signing.*` in a Gradle script or a
  tracked `.properties` file, which signs with values passed on the command line or
  committed next to the build.
- secret-build-config: a `buildConfigField`, `resValue` or `manifestPlaceholders` entry
  whose name looks like a secret (secret, token, password, passphrase, credential,
  private key, API/access/auth key, client secret, signing). Anything placed there is
  compiled into every APK and readable by anyone who has the file. Names ending in a
  `key` word (`OPENAI_KEY`, `openai.key`, `openaiKey`) and `bearer` count too. Model
  "tokens" as product words (`token_count`, `max_token_limit`, `maxTokensLimit`,
  `tokens_label`, `tokenizer`) are not treated as secrets. A bare plural such as
  `MAX_TOKENS` or `maxTokens` does count, because it can't be told apart from
  `GITHUB_TOKENS` by name; add a word such as `_LIMIT` or `Count`. camelCase names with
  more after `Token` (`githubTokenValue`, `authTokenProd`) count as their snake_case
  forms do.
- secret-property: a tracked `.properties` file with a key that looks like a secret or
  a signing setting (store file/password, key alias/password).
- secret-manifest-meta-data: a `<meta-data>` whose name looks like a secret in the
  AndroidManifest.xml of any shipped source set (`src/main`, `src/release`,
  `src/staging`, a flavor ...; every set except `test*` and `androidTest*`). Those
  manifests merge into the APK, so their values ship as well.

Comments are removed before matching, so prose and commented-out examples are allowed.
Findings name only the file, line and rule; no matched text or value is ever echoed.
The pinned secret scanner (scripts/check_secrets.py) still looks for secret values in
history. This guard checks structure: where a secret could be wired into the build. It
does not inspect third-party libraries, CI secrets, a signed release or a device.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]

KEY_FILE_SUFFIXES = (".jks", ".keystore", ".bks", ".p12", ".pfx", ".pk8", ".p8")
KEY_FILE_NAMES = ("key.properties", "keystore.properties", "signing.properties", "local.properties")
# JKS (0xFEEDFEED) and JCEKS (0xCECECECE) keystores carry no reliable file name.
KEYSTORE_MAGIC = (b"\xfe\xed\xfe\xed", b"\xce\xce\xce\xce")
SKIPPED_DIRECTORIES = {".git", ".gradle", "build", ".idea", "__pycache__", ".kotlin"}

SECRET_NAME = re.compile(
    r"secret|bearer|"
    # A token name counts unless it is a product word: token_count, maxTokensLimit,
    # tokens_label, tokenizer. A bare plural (MAX_TOKENS, maxTokens) counts, since it
    # can't be told apart from GITHUB_TOKENS, and so does camelCase such as
    # githubTokenValue, as GITHUB_TOKEN_VALUE already does.
    r"token(?:s(?![_.\-]?(?:count|limit|budget|label))|(?!s|iz|[_.\-]?(?:count|limit|budget|label)))|"
    r"passw(?:or)?d|passphrase|"
    r"credential|private[_.\-]?key|api[_.\-]?key|access[_.\-]?key|auth[_.\-]?key|signing|"
    r"(?:^|[_.\-])key$|(?-i:[a-z0-9]Key$)",
    re.IGNORECASE)
# Every source set except test sources merges its manifest into an APK.
SHIPPED_MANIFEST = re.compile(r"(?:^|/)src/(?!test|androidTest)[^/]+/AndroidManifest\.xml$")
SIGNING_PROPERTY_NAME = re.compile(
    r"store[_.\-]?(?:file|password)|key[_.\-]?(?:alias|password)", re.IGNORECASE)

QUOTE = r"""(?:"|')"""
SIGNING_LITERAL = re.compile(
    rf"\b(?:storePassword|keyPassword|keyAlias)\b\s*(?:=|\(|\s)\s*{QUOTE}|"
    rf"\bstoreFile\b\s*(?:=|\(|\s)\s*(?:(?:rootProject|project)\s*\.\s*)?"
    rf"(?:file\s*\(\s*)?{QUOTE}")
INJECTED_SIGNING = re.compile(r"android\s*\.\s*injected\s*\.\s*signing\b", re.IGNORECASE)
# buildConfigField("String", "NAME", ...) and resValue("string", "NAME", ...), Kotlin or Groovy.
BUILD_CONFIG_ENTRY = re.compile(
    rf"\b(?:buildConfigField|resValue)\b\s*\(?\s*{QUOTE}[^\"']*{QUOTE}\s*,\s*{QUOTE}([^\"']*){QUOTE}")
PLACEHOLDERS = re.compile(r"\bmanifestPlaceholders\b")
# Map keys only, never values: ["NAME"], "NAME" to v, put("NAME", v), Groovy [NAME: v] / ["NAME": v].
PLACEHOLDER_KEY = re.compile(
    rf"\[\s*{QUOTE}([^\"'\n]*){QUOTE}\s*\]|{QUOTE}([^\"'\n]*){QUOTE}\s*(?:\bto\b|:)|"
    rf"\bput\s*\(\s*{QUOTE}([^\"'\n]*){QUOTE}|"
    r"[\[,]\s*([A-Za-z_][\w.\-]*)\s*:")
ANDROID_XMLNS = "http://schemas.android.com/apk/res/android"
# Match a full <meta-data ...> tag without stopping at '>' inside quoted attribute values.
META_DATA_TAG = re.compile(r"""<meta-data(?=\s|/|>)(?:[^>"']|"[^"]*"|'[^']*')*>""", re.DOTALL)
XML_ATTR = re.compile(r"""([^\s=/>]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
ANDROID_XMLNS_DECL = re.compile(r"""\bxmlns:([^\s=/>]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
XML_ENTITY = re.compile(r"&(?:#(\d+)|#x([0-9a-fA-F]+)|(amp|lt|gt|quot|apos));")
XML_NAMED_ENTITIES = {"amp": "&", "lt": "<", "gt": ">", "quot": '"', "apos": "'"}


def strip_comments(text: str) -> str:
    """Blank `//` and nested `/* */` comments, keeping strings, backtick identifiers,
    offsets and newlines, so a quoted or backticked `//` or `/*` stays code."""
    n = len(text)
    out: list[str] = []
    i = 0

    def blank(segment: str) -> None:
        out.append("".join("\n" if ch == "\n" else " " for ch in segment))

    while i < n:
        if text.startswith("//", i):
            end = text.find("\n", i)
            end = n if end < 0 else end
            blank(text[i:end])
            i = end
        elif text.startswith("/*", i):
            depth, j = 1, i + 2
            while j < n and depth:
                if text.startswith("/*", j):
                    depth, j = depth + 1, j + 2
                elif text.startswith("*/", j):
                    depth, j = depth - 1, j + 2
                else:
                    j += 1
            blank(text[i:j])
            i = j
        elif text.startswith('"""', i) or text.startswith("'''", i):
            delim = text[i:i + 3]
            end = text.find(delim, i + 3)
            if end < 0:
                end = n
            else:
                end += 3
                while end < n and text[end] == delim[0]:
                    end += 1
            out.append(text[i:end])
            i = end
        elif text[i] == "`":
            # A backticked Kotlin identifier cannot span lines and may contain /*, // or quotes.
            end = text.find("`", i + 1)
            newline = text.find("\n", i + 1)
            if end >= 0 and (newline < 0 or end < newline):
                out.append(text[i:end + 1])
                i = end + 1
            else:
                out.append(text[i])
                i += 1
        elif text[i] in "\"'":
            quote, j = text[i], i + 1
            while j < n and text[j] != quote and text[j] != "\n":
                j += 2 if text[j] == "\\" else 1
            end = min(j + 1, n) if j < n and text[j] == quote else j
            out.append(text[i:end])
            i = end
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


def strip_xml_comments(text: str) -> str:
    return re.sub(r"<!--.*?-->", lambda m: re.sub(r"[^\n]", " ", m.group(0)), text, flags=re.DOTALL)


def placeholder_statement(text: str, start: int) -> str:
    """The manifestPlaceholders statement from start: to the end of its line, or further
    while a `(`, `[` or `{` opened on it is still open (a multi-line mapOf or map)."""
    depth, i, n = 0, start, len(text)
    while i < n:
        ch = text[i]
        if ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
            if depth < 0:
                break
        elif ch == "\n" and depth <= 0:
            break
        i += 1
    return text[start:i]


def scan_gradle(text: str) -> list[tuple[int, str]]:
    stripped = strip_comments(text)
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(stripped.split("\n"), start=1):
        if SIGNING_LITERAL.search(line):
            findings.append((number, "literal-signing-value"))
        if INJECTED_SIGNING.search(line):
            findings.append((number, "injected-signing-property"))
        if any(SECRET_NAME.search(m.group(1)) for m in BUILD_CONFIG_ENTRY.finditer(line)):
            findings.append((number, "secret-build-config"))
    for match in PLACEHOLDERS.finditer(stripped):
        statement = placeholder_statement(stripped, match.start())
        for key in PLACEHOLDER_KEY.finditer(statement):
            name = next(group for group in key.groups() if group is not None)
            if SECRET_NAME.search(name):
                line = stripped.count("\n", 0, match.start() + key.start()) + 1
                findings.append((line, "secret-build-config"))
    return sorted(set(findings))


def _properties_logical_lines(text: str) -> list[tuple[int, str]]:
    """Join Java .properties logical lines on odd trailing backslashes while preserving
    the 1-based starting line number of each entry."""
    lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    logical: list[tuple[int, str]] = []
    i, total = 0, len(lines)
    while i < total:
        segment = lines[i].lstrip(" \t\f")
        if not segment or segment[0] in "#!":
            i += 1
            continue
        start = i + 1
        parts: list[str] = []
        while True:
            backslashes = len(segment) - len(segment.rstrip("\\"))
            if backslashes % 2 == 1:
                parts.append(segment[:-1])
                i += 1
                if i >= total:
                    break
                segment = lines[i].lstrip(" \t\f")
            else:
                parts.append(segment)
                i += 1
                break
        logical.append((start, "".join(parts)))
    return logical


def _unescape_properties(raw: str) -> str:
    """Decode Java .properties \\uXXXX and backslash escapes."""
    out: list[str] = []
    i, n = 0, len(raw)
    while i < n:
        ch = raw[i]
        if ch != "\\" or i + 1 >= n:
            out.append(ch)
            i += 1
            continue
        nxt = raw[i + 1]
        if nxt == "u" and i + 6 <= n:
            hex_digits = raw[i + 2:i + 6]
            if all(c in "0123456789abcdefABCDEF" for c in hex_digits):
                out.append(chr(int(hex_digits, 16)))
                i += 6
                continue
        out.append({"t": "\t", "r": "\r", "n": "\n", "f": "\f"}.get(nxt, nxt))
        i += 2
    return "".join(out)


def _properties_key(line: str) -> str:
    """Extract and unescape the key from a logical Java .properties line."""
    i, n = 0, len(line)
    escaped = False
    while i < n:
        ch = line[i]
        if ch == "\\":
            escaped = not escaped
        else:
            if not escaped and ch in "=: \t\f":
                break
            escaped = False
        i += 1
    return _unescape_properties(line[:i])


def scan_properties(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for number, line in _properties_logical_lines(text):
        key = _properties_key(line)
        if not key:
            continue
        if INJECTED_SIGNING.search(key):
            findings.append((number, "injected-signing-property"))
        elif SECRET_NAME.search(key) or SIGNING_PROPERTY_NAME.search(key):
            findings.append((number, "secret-property"))
    return findings


def _unescape_xml(value: str) -> str:
    def replace(match: re.Match[str]) -> str:
        dec, hex_digits, named = match.groups()
        if named is not None:
            return XML_NAMED_ENTITIES[named]
        code = int(dec, 10) if dec is not None else int(hex_digits, 16)
        return chr(code) if 0 <= code <= 0x10FFFF else match.group(0)

    return XML_ENTITY.sub(replace, value)


def _android_name_attrs(text: str) -> set[str]:
    attrs = {"android:name"}
    for match in ANDROID_XMLNS_DECL.finditer(text):
        prefix = match.group(1)
        uri = match.group(2) if match.group(2) is not None else match.group(3)
        if _unescape_xml(uri) == ANDROID_XMLNS:
            attrs.add(f"{prefix}:name")
    return attrs


def scan_manifest(text: str) -> list[tuple[int, str]]:
    stripped = strip_xml_comments(text)
    name_attrs = _android_name_attrs(stripped)
    findings: list[tuple[int, str]] = []
    for tag in META_DATA_TAG.finditer(stripped):
        body = tag.group(0)[len("<meta-data"):-1]
        for attr in XML_ATTR.finditer(body):
            if attr.group(1) not in name_attrs:
                continue
            raw_value = attr.group(2) if attr.group(2) is not None else attr.group(3)
            if SECRET_NAME.search(_unescape_xml(raw_value)):
                findings.append((stripped.count("\n", 0, tag.start()) + 1, "secret-manifest-meta-data"))
                break
    return findings


def is_key_file(relative: str, head: bytes) -> bool:
    name = relative.rsplit("/", 1)[-1].lower()
    return name.endswith(KEY_FILE_SUFFIXES) or name in KEY_FILE_NAMES or head[:4] in KEYSTORE_MAGIC


def tracked_files(root: Path) -> list[str]:
    """Git-tracked paths when root is a work tree; otherwise every file under root."""
    try:
        result = subprocess.run(["git", "-C", str(root), "ls-files", "-z"], capture_output=True,
                                check=True, timeout=60)
        top = subprocess.run(["git", "-C", str(root), "rev-parse", "--show-toplevel"],
                             capture_output=True, check=True, text=True, timeout=60).stdout.strip()
        if Path(top).resolve() == root.resolve():
            return sorted(p for p in result.stdout.decode("utf-8").split("\0") if p)
    except (OSError, subprocess.SubprocessError, UnicodeDecodeError):
        pass
    files = []
    for path in root.rglob("*"):
        relative = path.relative_to(root)
        if path.is_file() and not SKIPPED_DIRECTORIES.intersection(relative.parts):
            files.append(relative.as_posix())
    return sorted(files)


def scan(root: Path) -> tuple[int, list[str]]:
    files = tracked_files(root)
    problems: list[str] = []
    for relative in files:
        path = root / relative
        if not path.is_file() or path.is_symlink():
            continue
        try:
            data = path.read_bytes()
        except OSError:
            problems.append(f"{relative}: unreadable-file")
            continue
        if is_key_file(relative, data):
            problems.append(f"{relative}: key-material-file")
            continue
        name = relative.rsplit("/", 1)[-1]
        if name.endswith((".gradle.kts", ".gradle")):
            scanner = scan_gradle
        elif name.endswith(".properties"):
            scanner = scan_properties
        elif SHIPPED_MANIFEST.search(relative):
            scanner = scan_manifest
        else:
            continue
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError:
            problems.append(f"{relative}: unreadable-file")
            continue
        problems.extend(f"{relative}:{number}: {rule}" for number, rule in scanner(text))
    return len(files), problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    count, problems = scan(args.root.resolve())
    if count == 0:
        print("signing material: no files found", file=sys.stderr)
        return 1
    if problems:
        print(f"signing material: {len(problems)} finding(s) in {count} files", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"signing material: none in {count} files")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
