"""Logging-sink guard for shipped Core and Preview sources (part of #89).

Runs in CI through the existing `test_android*.py` discovery step, so the real-tree
case below fails the build as soon as a sink lands in `core/src/main` or `preview/src/main`.
"""

import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("logging_sinks", ROOT / "scripts/check_logging_sinks.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def rules(text):
    return [rule for _, rule in check.scan_text(text)]


class LoggingSinkRulesTest(unittest.TestCase):
    def test_each_sink_is_rejected(self):
        cases = {
            "import android.util.Log": "android-log",
            "android.util.Log.d(TAG, draft.name)": "android-log",
            "Log.d(TAG, draft.name)": "android-log",
            "Log.wtf(TAG, \"x\")": "android-log",
            "Log . e ( TAG, error.message )": "android-log",
            "if (Log.isLoggable(TAG, 3)) Unit": "android-log",
            "println(workload)": "stdout-print",
            "print(workload)": "stdout-print",
            "kotlin.io.println(workload)": "stdout-print",
            "System.out.write(bytes)": "system-stream",
            "val stream = System.err": "system-stream",
            "error.printStackTrace()": "print-stack-trace",
            "import java.util.logging.Logger": "logging-framework",
            "import org.slf4j.LoggerFactory": "logging-framework",
            "import timber.log.Timber": "logging-framework",
            "import io.github.oshai.kotlinlogging.KotlinLogging": "logging-framework",
            "import com.google.firebase.crashlytics.FirebaseCrashlytics": "logging-framework",
            "import io.sentry.Sentry": "logging-framework",
            "import org.apache.commons.logging.LogFactory": "logging-framework",
            "import org.apache.log4j.Logger": "logging-framework",
            "xs.forEach(::println)": "stdout-print",
            "xs.forEach(::print)": "stdout-print",
            "xs.forEach(kotlin.io::println)": "stdout-print",
            "runCatching { }.onFailure(Throwable::printStackTrace)": "print-stack-trace",
            "val l = Log::d": "android-log",
            "import android.util.*\nval l = Log :: wtf": "android-log",
            'val s = "${println(draft.name)}"': "stdout-print",
            'val s = """a ${ if (x) { Log.d(T, x) } else "" } b"""': "android-log",
            'val s = "outer ${"inner ${error.printStackTrace()}"}"': "print-stack-trace",
        }
        for source, rule in cases.items():
            with self.subTest(source=source):
                self.assertIn(rule, rules(source))

    def test_prose_strings_and_lookalike_names_are_allowed(self):
        allowed = [
            "// Log.d(TAG, value) is never called here",
            "/* println(draft) */ val x = 1",
            "/* outer /* nested println() */ still comment Log.e() */ val y = 2",
            'val text = "use println( or Log.d( elsewhere"',
            'val raw = """\nSystem.out\nerror.printStackTrace()\n"""',
            "val quote = '\\'' ; val c = '\"'",
            "draftLog.d(1)",
            "history.println(entry)",
            "report.print(sheet)",
            "fun reprint(value: String) = value",
            "val catalogLog = DraftLog(entries)",
            "val f = report::printSheet",
            "val g = history::printer",
            "val h = draftLog::d",
            'val s = "$println and ${draft.name} and $Log"',
            'val s = "${map { "println(x)" }}"',
        ]
        for source in allowed:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))

    def test_crash_and_diagnostic_side_channels_are_rejected(self):
        cases = {
            "Thread.setDefaultUncaughtExceptionHandler { _, e -> report(e) }": "crash-handler",
            "Thread.setDefaultUncaughtExceptionHandler(handler)": "crash-handler",
            "Thread.defaultUncaughtExceptionHandler = handler": "crash-handler",
            "val previous = Thread.getDefaultUncaughtExceptionHandler()": "crash-handler",
            "worker.uncaughtExceptionHandler = handler": "crash-handler",
            "class CrashCatcher : Thread.UncaughtExceptionHandler": "crash-handler",
            "class C implements Thread.UncaughtExceptionHandler { }": "crash-handler",
            "import android.app.ApplicationExitInfo": "exit-info",
            "manager.getHistoricalProcessExitReasons(null, 0, 1)": "exit-info",
            "manager.setProcessStateSummary(draft.name.toByteArray())": "exit-info",
            "import android.os.StrictMode": "strict-mode",
            "StrictMode.setVmPolicy(policy)": "strict-mode",
            "android.os.StrictMode.ThreadPolicy.Builder().penaltyLog().build()": "strict-mode",
            "import android.os.DropBoxManager": "dropbox",
            "getSystemService(Context.DROPBOX_SERVICE)": "dropbox",
            "import android.os.Debug": "debug-dump",
            "android.os.Debug.dumpHprofData(path)": "debug-dump",
            "Debug.dumpHprofData(path)": "debug-dump",
            "Debug.startMethodTracing(\"draft\")": "debug-dump",
            "Debug.startMethodTracingSampling(name, 0, 1)": "debug-dump",
            "Debug.stopMethodTracing()": "debug-dump",
            "Debug.dumpService(\"activity\", fd, args)": "debug-dump",
            "Debug.attachJvmtiAgent(lib, null, loader)": "debug-dump",
            "val dump = Debug::dumpHprofData": "debug-dump",
            "import android.os.Trace": "system-trace",
            "Trace.beginSection(draft.name)": "system-trace",
            "Trace.endSection()": "system-trace",
            "Trace.beginAsyncSection(name, 1)": "system-trace",
            "Trace.setCounter(name, 1L)": "system-trace",
            "import androidx.tracing.trace": "system-trace",
            "import androidx.core.os.TraceCompat": "system-trace",
            "TraceCompat.beginSection(name)": "system-trace",
            "override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {}": "dumpsys",
            "public override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {}": "dumpsys",
            "@Override public void dump(String prefix, FileDescriptor fd, PrintWriter w, String[] a) {}": "dumpsys",
            "addDumpable(object : Dumpable { })": "dumpsys",
            "WebView.setWebContentsDebuggingEnabled(true)": "webview-debugging",
            "android.webkit.WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)": "webview-debugging",
            "val enable = WebView::setWebContentsDebuggingEnabled": "webview-debugging",
            "Looper.getMainLooper().setMessageLogging(printer)": "android-log",
            "Looper.getMainLooper().setMessageLogging(LogPrinter(3, TAG))": "android-log",
            "import android.util.LogPrinter": "android-log",
            "Thread.dumpStack()": "print-stack-trace",
            "java.lang.Thread.dumpStack()": "print-stack-trace",
            "import java.lang.Thread.dumpStack": "print-stack-trace",
            "val d = Thread::dumpStack": "print-stack-trace",
            "import org.acra.ACRA": "crash-reporter",
            "import com.bugsnag.android.Bugsnag": "crash-reporter",
            "import com.instabug.library.Instabug": "crash-reporter",
            "import com.datadog.android.Datadog": "crash-reporter",
            "import com.newrelic.agent.android.NewRelic": "crash-reporter",
            "import com.microsoft.appcenter.crashes.Crashes": "crash-reporter",
            "import io.embrace.android.embracesdk.Embrace": "crash-reporter",
            "import com.raygun.raygun4android.RaygunClient": "crash-reporter",
            "import com.rollbar.android.Rollbar": "crash-reporter",
            "import io.opentelemetry.api.GlobalOpenTelemetry": "crash-reporter",
            "import com.google.firebase.perf.FirebasePerformance": "crash-reporter",
            "import com.dynatrace.android.agent.Dynatrace": "crash-reporter",
            "import com.appdynamics.eumagent.runtime.Instrumentation": "crash-reporter",
            "import com.splunk.rum.SplunkRum": "crash-reporter",
            "import com.uxcam.UXCam": "crash-reporter",
            "import com.smartlook.android.core.api.Smartlook": "crash-reporter",
            "import com.logrocket.core.SDK": "crash-reporter",
            "import com.heapanalytics.android.Heap": "crash-reporter",
            'val s = "${Trace.beginSection(draft.name)}"': "system-trace",
            "EventLog.writeEvent(1, draft.name)": "android-log",
            "import android.util.EventLog": "android-log",
            "activityManager.setWatchHeapLimit(limit)": "debug-dump",
            "import android.os.ProfilingManager": "debug-dump",
            "import androidx.core.os.requestProfiling": "debug-dump",
            "JavaHeapDumpRequestBuilder().build()": "debug-dump",
            "SystemTraceRequestBuilder().build()": "debug-dump",
            "manager.addProfilingTriggers(triggers)": "debug-dump",
            "import kotlinx.coroutines.debug.DebugProbes": "debug-dump",
            "DebugProbes.dumpCoroutines()": "debug-dump",
            "import com.microsoft.clarity.Clarity": "crash-reporter",
            "import com.fullstory.FS": "crash-reporter",
            "import com.posthog.android.PostHogAndroid": "crash-reporter",
            "import com.contentsquare.android.Contentsquare": "crash-reporter",
            "import io.bitdrift.capture.Capture": "crash-reporter",
            "import com.shakebugs.shake.Shake": "crash-reporter",
            "import leakcanary.LeakCanary": "crash-reporter",
            "import android.app.ApplicationErrorReport": "crash-reporter",
            "startActivity(Intent(Intent.ACTION_APP_ERROR))": "crash-reporter",
        }
        for source, rule in cases.items():
            with self.subTest(source=source):
                self.assertIn(rule, rules(source))

    def test_wildcard_imports_do_not_hide_platform_debug_trace_or_log(self):
        cases = {
            "import android.os.*\nval heap = Debug.getNativeHeapAllocatedSize()": "debug-dump",
            "import android.os.*\nfun f(p: String) { Debug\n  .dumpHprofData(p) }": "debug-dump",
            "import android.os.*\nval on = Trace.isEnabled()": "system-trace",
            "import android.os.*\nfun f(n: String) { Trace\n  .beginSection(n) }": "system-trace",
            "import android.os.*;\nclass C { void f() { Debug.dumpHprofData(p); } }": "debug-dump",
            "import android.util.*\nfun f(s: String) { Log\n  .d(TAG, s) }": "android-log",
            "import android.util.*\nval text = Log.getStackTraceString(error)": "android-log",
            "import java.io.File; import android.os.*\nval heap = Debug.getPss()": "debug-dump",
        }
        for source, rule in cases.items():
            with self.subTest(source=source):
                self.assertIn(rule, rules(source))

    def test_bare_names_are_allowed_without_a_platform_wildcard_import(self):
        allowed = [
            "import ai.pickyour.core.cache.*\nval t = Trace(draft.id)\nval d = Debug.label",
            "import java.nio.file.StandardOpenOption.*\nval log = Log(entries)",
            "// import android.os.*\nval t = Trace(draft.id)",
            'val s = "import android.os.*"\nval t = Trace(draft.id)',
            "import android.os.Bundle\nval t = Trace(draft.id)",
            "import android.os.*\nval t = DraftTrace(1)\nval d = isDebugBuild\nval x = state.Debug",
            "val label = EventLogLabel\nval heap = watchHeapLimitLabel",
            "data class Settings(val messageLogging: Boolean)",
            "val handler = uncaughtExceptionLabel",
            "import androidx.core.os.BundleCompat",
        ]
        for source in allowed:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))

    def test_calls_split_across_lines_are_rejected(self):
        cases = {
            "fun f(p: String) {\n  android.os\n    .Debug\n    .dumpHprofData(p)\n}": "debug-dump",
            "fun f(n: String) {\n  android.os.\n    Trace\n    .beginSection(n)\n}": "system-trace",
            "fun f(s: String) {\n  android.util\n    .Log.d(TAG, s)\n}": "android-log",
            "fun f(s: String) {\n  Log\n    .d(TAG, s)\n}": "android-log",
            "fun f() {\n  Thread\n    .dumpStack()\n}": "print-stack-trace",
            "fun f(s: String) {\n  System\n    .out.println(s)\n}": "system-stream",
            "override fun\n dump(prefix: String, fd: FileDescriptor?, w: PrintWriter, a: Array<out String>?) {}": "dumpsys",
            "override\nfun dump(prefix: String, fd: FileDescriptor?, w: PrintWriter, a: Array<out String>?) {}": "dumpsys",
            "override final fun dump(prefix: String, fd: FileDescriptor?, w: PrintWriter, a: Array<out String>?) {}": "dumpsys",
            "protected void\ndump(FileDescriptor fd, PrintWriter w, String[] a) {}": "dumpsys",
            "val ok = WebView\n  .setWebContentsDebuggingEnabled(true)": "webview-debugging",
        }
        for source, rule in cases.items():
            with self.subTest(source=source):
                self.assertIn(rule, rules(source))

    def test_split_finding_reports_the_line_where_it_starts(self):
        source = "val a = 1\nandroid.os\n  .Debug\n  .dumpHprofData(p)\n"
        self.assertEqual([(2, "debug-dump")], check.scan_text(source))

    def test_thread_group_crash_handler_is_rejected(self):
        source = 'val g = object : ThreadGroup("drafts") {\n  override fun uncaughtException(t: Thread, e: Throwable) { save(e) }\n}'
        self.assertEqual([(2, "crash-handler")], check.scan_text(source))

    def test_androidx_core_trace_is_rejected(self):
        self.assertIn("system-trace", rules("import androidx.core.os.trace"))

    def test_backticked_name_with_a_quote_does_not_hide_the_rest_of_the_line(self):
        source = "fun `don't keep`(d: Draft) { android.util.Log.d(TAG, d.body) }"
        self.assertEqual([(1, "android-log")], check.scan_text(source))
        self.assertEqual([], rules("fun `don't log`(d: Draft) = d.id"))

    def test_one_finding_per_rule_per_line(self):
        self.assertEqual([(2, "debug-dump")], check.scan_text("import android.os.*\nDebug.dumpHprofData(p)"))

    def test_side_channel_prose_and_lookalike_names_are_allowed(self):
        allowed = [
            "// StrictMode and Debug.dumpHprofData are never used here",
            "/* Trace.beginSection(name) */ val x = 1",
            'val text = "Thread.setDefaultUncaughtExceptionHandler"',
            'val raw = """\nDropBoxManager\nThread.dumpStack()\n"""',
            "CurrentDraftTrace.evaluate(this, request)",
            "val trace = DraftTrace.beginSection(x)",
            "val debug = BuildDebug.dumpHprofData",
            "if (BuildConfig.DEBUG) Unit",
            "val handler = draftUncaughtExceptionHandlerName",
            "fun dump(state: Draft) = state.id",
            "val summary = processSummary",
            "val dumpable = isDumpableValue",
            "workerThread.dumpStackLabel()",
            "val printer = DraftLogPrinterName",
            "val webContentsDebuggingEnabledLabel = 1",
        ]
        for source in allowed:
            with self.subTest(source=source):
                self.assertEqual([], rules(source))

    def test_line_numbers_survive_stripped_comments_and_strings(self):
        source = '/* one\ntwo */\nval s = """\nthree\n"""\nprintln(s)\n'
        self.assertEqual([(6, "stdout-print")], check.scan_text(source))

    def test_stripping_keeps_every_offset(self):
        source = 'a /* b /* c */ d */ "e ${f("g")} h" \'\\\'\' """i ${j} k""" // l\nm'
        stripped = check.strip_code(source)
        self.assertEqual(len(source), len(stripped))
        self.assertEqual(source.count("\n"), stripped.count("\n"))
        self.assertIn("f(", stripped)
        self.assertNotIn("g", stripped)

    def test_unterminated_template_does_not_hide_later_lines(self):
        self.assertEqual([(2, "stdout-print")], check.scan_text('val s = "${x\nprintln(s)'))

    def test_unterminated_literal_does_not_hide_later_lines(self):
        self.assertEqual([(2, "stdout-print")], check.scan_text('val s = "open\nprintln(s)'))


class LoggingSinkTreeTest(unittest.TestCase):
    def write(self, root, relative, text):
        path = Path(root) / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def run_main(self, root):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = check.main(["--root", str(root)])
        return code, out.getvalue(), err.getvalue()

    def test_findings_name_file_line_and_rule_without_echoing_source(self):
        with tempfile.TemporaryDirectory() as root:
            self.write(root, "core/src/main/kotlin/A.kt", "val ok = 1\n")
            self.write(root, "preview/src/main/kotlin/B.kt", "\nLog.d(TAG, \"PRIVATE_DRAFT_TEXT\")\n")
            code, _, err = self.run_main(root)
        self.assertEqual(1, code)
        self.assertIn("preview/src/main/kotlin/B.kt:2: android-log", err)
        self.assertNotIn("PRIVATE_DRAFT_TEXT", err)
        self.assertNotIn("TAG", err)

    def test_test_sources_are_not_checked(self):
        with tempfile.TemporaryDirectory() as root:
            self.write(root, "core/src/main/kotlin/A.kt", "val ok = 1\n")
            self.write(root, "core/src/test/kotlin/ATest.kt", "println(\"fixture\")\n")
            self.write(root, "preview/src/test/kotlin/BTest.kt", "import android.util.Log\n")
            code, out, _ = self.run_main(root)
        self.assertEqual(0, code)
        self.assertIn("none in 1 Core and Preview main sources", out)

    def test_java_and_build_scripts_under_main_are_checked(self):
        with tempfile.TemporaryDirectory() as root:
            self.write(root, "preview/src/main/java/C.java", "class C { void f(Exception e) { e.printStackTrace(); } }\n")
            self.write(root, "core/src/main/kotlin/build.kts", "\nprintln(\"configured\")\n")
            code, _, err = self.run_main(root)
        self.assertEqual(1, code)
        self.assertIn("C.java:1: print-stack-trace", err)
        self.assertIn("build.kts:2: stdout-print", err)

    def test_empty_tree_fails_closed(self):
        with tempfile.TemporaryDirectory() as root:
            code, _, err = self.run_main(root)
        self.assertEqual(1, code)
        self.assertIn("no Core or Preview main sources", err)

    def test_unreadable_source_fails_closed(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / "core/src/main/kotlin/D.kt"
            path.parent.mkdir(parents=True)
            path.write_bytes(b"\xff\xfe\x00bad")
            code, _, err = self.run_main(root)
        self.assertEqual(1, code)
        self.assertIn("core/src/main/kotlin/D.kt: unreadable-source", err)

    def test_repository_main_sources_have_no_logging_sinks(self):
        code, out, err = self.run_main(ROOT)
        self.assertEqual(0, code, err)
        count = int(out.split("none in ")[1].split()[0])
        self.assertGreater(count, 100, "the guard must see the real Core and Preview sources")


if __name__ == "__main__":
    unittest.main()
