#!/usr/bin/env python3
"""Reject logging sinks in shipped Core and Preview sources (part of #89).

The preview has no logging path today. Diagnostics leave the app only through the
reviewed, consented report in docs/LOCAL_DIAGNOSTICS.md. A single `Log.d`, `println`
or `printStackTrace` could copy private draft content, workload text, share capabilities
or exception detail into logcat or a crash report, where any attached tool can read it.
This guard keeps that true by rejecting every call, callable reference (`::println`)
or import of a known logging sink or crash reporter in `core/src/main` and
`preview/src/main`. Test sources are not shipped and are not checked.

Crash and diagnostic side channels are rejected the same way, because each one can
carry private state out of the process without a log call: an uncaught-exception
handler or process exit summary (where a crash report starts), `StrictMode` penalties
(which write stack traces to logcat or DropBox), `DropBoxManager`, heap dumps and method
tracing (`android.os.Debug`), system trace sections (`Trace`, `TraceCompat`,
`androidx.tracing`), `dumpsys` output (`dump` overrides, `Dumpable`), WebView remote debugging, main-looper message
logging, `EventLog`, `Thread.dumpStack`, system heap dumps and on-device profiling,
coroutine debug dumps, the platform's `ApplicationErrorReport` and the common
crash-reporting, performance-monitoring and session-replay SDKs. After a wildcard import
of `android.os` or `android.util`, any bare `Debug`, `Trace` or `Log` is a finding.
Rules match across line breaks, so splitting a call over several lines does not hide it.

Comments and string literals are removed before matching, so prose that mentions a sink
is allowed; code inside a `${...}` string template is still checked. Findings name
only the file, line and rule; source text is never echoed. The check proves only that these sinks are absent from source. It does not inspect
third-party libraries, the platform, release builds or a device log.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCE_ROOTS = ("core/src/main", "preview/src/main")
SUFFIXES = (".kt", ".kts", ".java")

LOG_METHODS = r"(?:v|d|i|w|e|wtf|println|isLoggable)"

# Each call rule also matches a callable reference (`::println`, `Throwable::printStackTrace`,
# `Log::d`), which never has `(` after the name and needs no import.
RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("android-log", re.compile(
        r"\bandroid\s*\.\s*util\s*\.\s*Log\b|"
        rf"(?<![\w.])Log\s*(?:\.\s*{LOG_METHODS}\s*\(|::\s*{LOG_METHODS}\b)|"
        # LogPrinter writes to logcat; message logging prints every main-looper dispatch.
        r"\bLogPrinter\b|\bsetMessageLogging\b|"
        # EventLog writes to logcat's `events` buffer.
        r"\bEventLog\b")),
    ("stdout-print", re.compile(
        r"(?<![\w.])(?:kotlin\s*\.\s*io\s*\.\s*)?print(?:ln)?\s*\(|::\s*print(?:ln)?\b")),
    ("system-stream", re.compile(r"\bSystem\s*\.\s*(?:out|err)\b")),
    ("print-stack-trace", re.compile(
        r"\.\s*printStackTrace\s*\(|::\s*printStackTrace\b|"
        r"\bThread\s*(?:\.|::)\s*dumpStack\b")),
    ("logging-framework", re.compile(
        r"\b(?:java\s*\.\s*util\s*\.\s*logging|org\s*\.\s*slf4j|timber\s*\.\s*log|"
        r"org\s*\.\s*apache\s*\.\s*(?:logging|log4j|commons\s*\.\s*logging)|"
        r"ch\s*\.\s*qos\s*\.\s*logback|mu\s*\.\s*KotlinLogging|"
        r"io\s*\.\s*github\s*\.\s*oshai\s*\.\s*kotlinlogging|"
        r"com\s*\.\s*google\s*\.\s*firebase\s*\.\s*crashlytics|io\s*\.\s*sentry)\b")),
    # Crash and diagnostic side channels: each can move private state out of the process
    # without a log call, so none ships until a reviewed, redacting design replaces this rule.
    ("crash-handler", re.compile(
        r"\b(?:[sg]et)?(?:[Dd]efault)?[Uu]ncaughtExceptionHandler\b|"
        # A ThreadGroup subclass that overrides uncaughtException is a crash handler too.
        r"\buncaughtException\b")),
    ("exit-info", re.compile(
        r"\b(?:ApplicationExitInfo|getHistoricalProcessExitReasons|"
        r"setProcessStateSummary|processStateSummary)\b")),
    ("strict-mode", re.compile(r"\bStrictMode\b")),
    ("dropbox", re.compile(r"\b(?:DropBoxManager|DROPBOX_SERVICE)\b")),
    ("debug-dump", re.compile(
        r"\bandroid\s*\.\s*os\s*\.\s*Debug\b|"
        r"\bDebug\s*(?:\.|::)\s*(?:dumpHprofData|dumpService|attachJvmtiAgent|"
        r"(?:start|stop)(?:Method|Native)Tracing\w*|enableEmulatorTraceOutput)\b|"
        # System-taken heap dumps and on-device profiling (Android 15 ProfilingManager,
        # androidx.core requestProfiling), and kotlinx coroutine dumps to standard output.
        r"\b(?:setWatchHeapLimit|ProfilingManager|ProfilingTrigger|addProfilingTriggers|"
        r"requestProfiling|registerForAllProfilingResults|"
        r"(?:JavaHeapDump|HeapProfile|StackSampling|SystemTrace)RequestBuilder|DebugProbes)\b|"
        r"\bkotlinx\s*\.\s*coroutines\s*\.\s*debug\b")),
    ("system-trace", re.compile(
        r"\bandroid\s*\.\s*os\s*\.\s*Trace\b|\bandroidx\s*\.\s*tracing\b|\bTraceCompat\b|"
        r"\bandroidx\s*\.\s*core\s*\.\s*os\s*\.\s*trace\b|"
        r"\bTrace\s*(?:\.|::)\s*(?:beginSection|endSection|beginAsyncSection|endAsyncSection|"
        r"setCounter|traceCounter|forceEnableAppTracing)\b")),
    ("dumpsys", re.compile(
        r"\boverride\s+(?:\w+\s+){0,4}fun\s+dump\s*\(|\bvoid\s+dump\s*\(|\b(?:add|remove)?Dumpable\b")),
    # Remote debugging opens every WebView's DOM, network and console to chrome://inspect.
    ("webview-debugging", re.compile(r"\bsetWebContentsDebuggingEnabled\b")),
    ("crash-reporter", re.compile(
        r"\b(?:org\s*\.\s*acra|com\s*\.\s*bugsnag|com\s*\.\s*instabug|com\s*\.\s*datadog|"
        r"com\s*\.\s*newrelic|com\s*\.\s*microsoft\s*\.\s*appcenter|io\s*\.\s*embrace|"
        r"com\s*\.\s*raygun|(?:com|io)\s*\.\s*rollbar|io\s*\.\s*opentelemetry|"
        r"com\s*\.\s*google\s*\.\s*firebase\s*\.\s*perf|com\s*\.\s*dynatrace|"
        r"com\s*\.\s*appdynamics|com\s*\.\s*splunk\s*\.\s*rum|com\s*\.\s*uxcam|"
        r"com\s*\.\s*smartlook|com\s*\.\s*logrocket|com\s*\.\s*heapanalytics|"
        r"com\s*\.\s*microsoft\s*\.\s*clarity|com\s*\.\s*fullstory|com\s*\.\s*posthog|"
        r"com\s*\.\s*contentsquare|io\s*\.\s*bitdrift|com\s*\.\s*shakebugs|leakcanary)\b|"
        # The platform's own crash report, sent to the installer through ACTION_APP_ERROR.
        r"\b(?:ApplicationErrorReport|ACTION_APP_ERROR)\b")),
)

# After a wildcard import of the package, a bare `Debug`, `Trace` or `Log` is the platform
# class with no package name in front of it, and the method can follow on a later line or
# behind a name the rules do not list. In such a file every bare reference is a finding.
WILDCARD_RULES: tuple[tuple[re.Pattern[str], str, re.Pattern[str]], ...] = (
    (re.compile(r"\bimport\s+android\s*\.\s*os\s*\.\s*\*"),
     "debug-dump", re.compile(r"(?<![\w.])Debug\b")),
    (re.compile(r"\bimport\s+android\s*\.\s*os\s*\.\s*\*"),
     "system-trace", re.compile(r"(?<![\w.])Trace\b")),
    (re.compile(r"\bimport\s+android\s*\.\s*util\s*\.\s*\*"),
     "android-log", re.compile(r"(?<![\w.])Log\b")),
)


def strip_code(text: str) -> str:
    """Blank comments and string/char literals, keeping every offset and newline.

    Kotlin block comments nest. Raw strings (\"\"\"...\"\"\") and escaped quotes are
    handled. Code inside a `${...}` template expression is kept and scanned like any
    other code, so `"${println(draft.name)}"` is still a finding. Simple `$name`
    templates are plain identifiers and are blanked with the string.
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
                # A backticked Kotlin name is one identifier, even with a quote inside.
                end = text.find("`", i + 1)
                end = n if end < 0 or "\n" in text[i:end] else end + 1
                out.append(text[i:end])
                i = end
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
    """Match each rule over the whole stripped text, so a call split across lines
    (`android.os\n    .Debug\n    .dumpHprofData(p)`) is still found. A finding is
    reported once per rule on the line where its match starts."""
    stripped = strip_code(text)
    rules = RULES + tuple(
        (rule, pattern) for wildcard, rule, pattern in WILDCARD_RULES if wildcard.search(stripped))
    order = {rule: index for index, (rule, _) in enumerate(RULES)}
    found = {
        (stripped.count("\n", 0, match.start()) + 1, rule)
        for rule, pattern in rules for match in pattern.finditer(stripped)
    }
    return sorted(found, key=lambda finding: (finding[0], order[finding[1]]))


def source_files(root: Path) -> list[Path]:
    files: list[Path] = []
    for relative in SOURCE_ROOTS:
        base = root / relative
        if base.is_dir():
            files.extend(p for p in base.rglob("*") if p.is_file() and p.suffix in SUFFIXES)
    return sorted(files)


def scan(root: Path) -> tuple[int, list[str]]:
    files = source_files(root)
    problems: list[str] = []
    for path in files:
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            problems.append(f"{path.relative_to(root).as_posix()}: unreadable-source")
            continue
        for number, rule in scan_text(text):
            problems.append(f"{path.relative_to(root).as_posix()}:{number}: {rule}")
    return len(files), problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    count, problems = scan(args.root.resolve())
    if count == 0:
        print("logging sinks: no Core or Preview main sources found", file=sys.stderr)
        return 1
    if problems:
        print(f"logging sinks: {len(problems)} finding(s) in {count} source files", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"logging sinks: none in {count} Core and Preview main sources")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
