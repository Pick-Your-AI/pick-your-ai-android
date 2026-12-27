#!/usr/bin/env python3
"""Keep network primitives in Core and Preview main sources behind core/network (part of #58).

`core/src/main/kotlin/ai/pickyour/core/network/` holds the only network transport,
`PolicyHttpsClient`. It applies `EndpointPolicy`, `RedirectPolicy` and the timeouts, and
every failure leaves it as a typed `TransportResult`. Any other code that opens a URL
connection, a socket, a DNS lookup, an HTTP client library or a WebView would skip that
allowlist, those timeouts and that typed failure boundary, and could run network work
wherever it is called, including the UI thread. This guard rejects those primitives, and
code that changes the process-wide cookie, credential, proxy, cache or TLS defaults the
client relies on, anywhere in `core/src/main` and `preview/src/main` outside that package.
Test sources are not shipped and are not checked.

Exception types such as `SocketTimeoutException` or `UnknownHostException` are allowed:
mapping a failure to a typed result opens nothing. `java.net.URI` and
`URLEncoder`/`URLDecoder` are allowed too; they parse text and do no IO.

Comments and string literals are removed before matching, so prose that mentions a
primitive is allowed; code inside a `${...}` string template is still checked. Findings
name only the file, line and rule; source text is never echoed. This proves only that
these primitives are absent from source outside the boundary. It does not inspect
third-party libraries, the platform, reflection, release builds or a running device.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCE_ROOTS = ("core/src/main", "preview/src/main")
SUFFIXES = (".kt", ".kts", ".java")
# The one reviewed transport boundary. Matched as an exact directory prefix of the
# repository-relative path, never as a substring, so `.../network2/` or a Preview
# package named `network` gets no allowance.
BOUNDARY = "core/src/main/kotlin/ai/pickyour/core/network/"


def dotted(name: str) -> str:
    """`java.net.http` -> a pattern that also accepts whitespace around each dot."""
    return r"\s*\.\s*".join(re.escape(part) for part in name.split("."))


RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("url-connection", re.compile(
        r"\b(?:Http|Https|Jar)?URLConnection\b|"
        r"(?:\.|::)\s*(?:openConnection|openStream)\b|"
        r"\.\s*toURL\s*\(|"
        rf"\b{dotted('java.net.URL')}\b")),
    ("socket", re.compile(
        r"\b(?:Server|Datagram|Multicast)?Socket\b|"
        r"\b\w*SocketFactory\b|"
        r"\bSSL(?:Server)?Socket(?:Factory)?\b|\bSSLContext\b|\bSSLEngine\b|"
        r"\b(?:Asynchronous)?(?:Server)?SocketChannel\b|\b(?:Asynchronous)?DatagramChannel\b")),
    ("dns-or-address", re.compile(r"\bInet(?:4|6)?Address\b|\bInetSocketAddress\b")),
    ("http-client-library", re.compile(
        r"\b(?:" + "|".join(dotted(name) for name in (
            "java.net.http", "android.net.http", "okhttp3", "com.squareup.okhttp",
            "retrofit2", "io.ktor.client", "com.android.volley", "org.apache.http",
            "org.chromium.net", "io.grpc",
        )) + r")\b|\bHttpClient\b")),
    # A star import hides which class a later bare call (`URL(raw).getContent()`,
    # `SSLCertificateSocketFactory.getDefault(...)`) comes from, so the named rules above
    # could not see it. No Core or Preview source needs one of these packages whole.
    ("wildcard-network-import", re.compile(
        r"\bimport\s+(?:" + "|".join(dotted(name) for name in (
            "java.net", "java.net.http", "javax.net", "javax.net.ssl", "android.net",
            "android.net.http", "android.webkit",
        )) + r")\s*\.\s*\*")),
    ("webview-or-download", re.compile(
        rf"\b{dotted('android.webkit')}\b|\bWebView\b|\bDownloadManager\b")),
    ("process-network-default", re.compile(
        r"\bCookieHandler\b|\bCookieManager\b|\bResponseCache\b|\bProxySelector\b|"
        rf"\b{dotted('java.net.Authenticator')}\b|\bAuthenticator\s*\.\s*setDefault\b|"
        r"\bsetURLStreamHandlerFactory\b|\bsetDefaultSSLSocketFactory\b|"
        r"\bsetDefaultHostnameVerifier\b")),
)


def strip_code(text: str) -> str:
    """Blank comments and string/char literals, keeping every offset and newline.

    Kotlin block comments nest. Raw strings (\"\"\"...\"\"\") and escaped quotes are
    handled. Backticked Kotlin identifiers stay intact on a single line so quotes,
    comment markers or braces inside them do not start literals, comments or template
    boundaries. Code inside a `${...}` template expression is kept and scanned like any
    other code. Simple `$name` templates are plain identifiers and are blanked with
    the string.
    """
    n = len(text)
    out: list[str] = []

    def blank(segment: str) -> None:
        out.append("".join("\n" if ch == "\n" else " " for ch in segment))

    def comment(i: int) -> int:
        depth, j = 1, i + 2
        while j < n and depth:
            if text.startswith("/*", j):
                depth, j = depth + 1, j + 2
            elif text.startswith("*/", j):
                depth, j = depth - 1, j + 2
            else:
                j += 1
        blank(text[i:j])
        return j

    def char(i: int) -> int:
        j = i + 1
        while j < n and text[j] != "'" and text[j] != "\n":
            j += 2 if text[j] == "\\" else 1
        end = min(j + 1, n) if j < n and text[j] == "'" else j
        blank(text[i:end])
        return end

    def backtick(i: int) -> int:
        # A backticked Kotlin name is one identifier on a single line, even with quotes,
        # comment markers or braces inside.
        end = text.find("`", i + 1)
        line_end = text.find("\n", i + 1)
        if end < 0 or (line_end >= 0 and end > line_end):
            end = n if line_end < 0 else line_end
        else:
            end += 1
        out.append(text[i:end])
        return end

    def string(i: int, raw: bool) -> int:
        quote = '"""' if raw else '"'
        blank(quote)
        j = i + len(quote)
        while j < n:
            if raw and text.startswith('"""', j):
                end = j + 3
                while end < n and text[end] == '"':
                    end += 1
                blank(text[j:end])
                return end
            if not raw and text[j] == '"':
                blank('"')
                return j + 1
            if not raw and text[j] == "\n":
                return j  # unterminated: the next line is code again
            if not raw and text[j] == "\\":
                blank(text[j:j + 2])
                j += 2
            elif text.startswith("${", j):
                blank("${")
                j = code(j + 2, template=True)
            else:
                blank(text[j])
                j += 1
        return j

    def code(i: int, template: bool) -> int:
        braces = 0
        while i < n:
            if text.startswith("//", i):
                end = text.find("\n", i)
                end = n if end < 0 else end
                blank(text[i:end])
                i = end
            elif text.startswith("/*", i):
                i = comment(i)
            elif text.startswith('"""', i):
                i = string(i, raw=True)
            elif text[i] == '"':
                i = string(i, raw=False)
            elif text[i] == "`":
                i = backtick(i)
            elif text[i] == "'":
                i = char(i)
            elif template and text[i] == "}" and braces == 0:
                blank("}")
                return i + 1
            else:
                if template and text[i] == "{":
                    braces += 1
                elif template and text[i] == "}":
                    braces -= 1
                out.append(text[i])
                i += 1
        return i

    code(0, template=False)
    return "".join(out)


def scan_text(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for number, line in enumerate(strip_code(text).split("\n"), start=1):
        for rule, pattern in RULES:
            if pattern.search(line):
                findings.append((number, rule))
    return findings


def source_files(root: Path) -> list[Path]:
    files: list[Path] = []
    for relative in SOURCE_ROOTS:
        base = root / relative
        if base.is_dir():
            files.extend(p for p in base.rglob("*") if p.is_file() and p.suffix in SUFFIXES)
    return sorted(files)


def root_problems(root: Path) -> list[str]:
    """Fail closed when a configured root is gone or another module ships unscanned code.

    A renamed Preview root would otherwise narrow the guard to Core without a word, and a
    new module (modules.toml plans `data` for network adapters) would never be scanned.
    Build-type and flavor source sets (`preview/src/debug`) ship in their APK too, so
    any `*/src/<set>` with code counts; only test source sets (`test*`, `androidTest*`)
    are skipped. A source set with no Kotlin or Java source, such as today's
    resource-only `config/src/main`, needs no entry.
    """
    problems = [f"{relative}: missing-source-root" for relative in SOURCE_ROOTS
                if not (root / relative).is_dir()]
    for base in sorted(root.glob("*/src/*")):
        relative = base.relative_to(root).as_posix()
        if relative in SOURCE_ROOTS or not base.is_dir() or \
                base.name.startswith(("test", "androidTest")):
            continue
        if any(p.is_file() and p.suffix in SUFFIXES for p in base.rglob("*")):
            problems.append(f"{relative}: unscanned-source-root")
    return problems


def inside_boundary(relative: str) -> bool:
    return relative.startswith(BOUNDARY)


def scan(root: Path) -> tuple[int, int, list[str]]:
    """Return (files checked, files inside the boundary, findings)."""
    files = source_files(root)
    checked = allowed = 0
    problems: list[str] = root_problems(root)
    for path in files:
        relative = path.relative_to(root).as_posix()
        if inside_boundary(relative):
            allowed += 1
            continue
        checked += 1
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{relative}: unreadable-source")
            continue
        for number, rule in scan_text(text):
            problems.append(f"{relative}:{number}: {rule}")
    return checked, allowed, problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    checked, allowed, problems = scan(args.root.resolve())
    if checked == 0 and not problems:
        print("network boundary: no Core or Preview main sources outside core/network found",
              file=sys.stderr)
        return 1
    if problems:
        print(f"network boundary: {len(problems)} finding(s) in {checked} source files "
              "outside core/network", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"network boundary: no network primitives in {checked} Core and Preview main "
          f"sources outside core/network ({allowed} files inside it not checked)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
