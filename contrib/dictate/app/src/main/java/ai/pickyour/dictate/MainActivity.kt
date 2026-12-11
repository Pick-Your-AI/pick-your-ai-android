package ai.pickyour.dictate

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as DictateApp
        setContent {
            PyaTheme { Root(app) }
        }
    }

    override fun onResume() { super.onResume(); (application as DictateApp).engine.refreshPresence() }

    // Debug hook: adb shell am start -n ai.pickyour.dictate/.MainActivity --es test_wav <path> [--es speak <text>]
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val e = (application as DictateApp).engine
        intent.getStringExtra("load")?.split(",")?.forEach { if (it == "speech") e.loadSpeech() else if (it == "tts") e.loadTts() }
        intent.getStringExtra("test_wav")?.let { e.transcribeWav(it) }
        intent.getStringExtra("speak")?.let { e.speak(it) }
    }
}

private enum class Page(val title: String) { PANEL("Panel"), LOGS("Logs") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root(app: DictateApp) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(Page.PANEL) }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(Modifier.width(240.dp)) {
                Text("Dictate", Modifier.padding(20.dp), style = MaterialTheme.typography.titleLarge)
                HorizontalDivider()
                NavigationDrawerItem(
                    label = { Text("Panel") }, icon = { Icon(Icons.Default.Mic, null) }, selected = page == Page.PANEL,
                    onClick = { page = Page.PANEL; scope.launch { drawer.close() } }, modifier = Modifier.padding(8.dp),
                )
                NavigationDrawerItem(
                    label = { Text("Logs") }, icon = { Icon(Icons.AutoMirrored.Filled.List, null) }, selected = page == Page.LOGS,
                    onClick = { page = Page.LOGS; scope.launch { drawer.close() } }, modifier = Modifier.padding(horizontal = 8.dp),
                )
                Spacer(Modifier.weight(1f))
                Text("session ${fmtFull(app.store.session)}", Modifier.padding(16.dp), fontSize = 11.sp, color = Pya.muted)
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(page.title) },
                    navigationIcon = { IconButton({ scope.launch { if (drawer.isOpen) drawer.close() else drawer.open() } }) { Icon(Icons.Default.Menu, "menu") } },
                )
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (page) { Page.PANEL -> PanelPage(app); Page.LOGS -> LogsPage(app) }
            }
        }
    }
}

// ---------------------------------------------------------------- panel

@Composable
private fun PanelPage(app: DictateApp) {
    val e = app.engine
    val speech by e.speech.collectAsState()
    val tts by e.tts.collectAsState()
    val rec by e.recording.collectAsState()
    val busy by e.busy.collectAsState()
    val lvl by e.level.collectAsState()
    val mem by e.memMb.collectAsState()
    val rev by app.store.rev.collectAsState()
    val transcripts = remember(rev) { app.store.transcripts(10) }
    val ctx = LocalContext.current
    var micOk by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micOk = ok
        app.store.log(if (ok) Level.INFO else Level.WARN, Source.UI, "mic permission ${if (ok) "granted" else "denied"}")
        if (ok) e.startRecording()
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ResourceCard(e) }
        item { ModelRow("Speech", speech, e::loadSpeech, e::unloadSpeech) }
        item { ModelRow("TTS", tts, e::loadTts, e::unloadTts) }
        item {
            Card {
                Column(Modifier.padding(14.dp).fillMaxWidth()) {
                    Text("Transcription", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { if (micOk) e.startRecording() else perm.launch(Manifest.permission.RECORD_AUDIO) },
                            enabled = !rec && speech.status == ModelStatus.LOADED && busy == null,
                        ) { Icon(Icons.Default.Mic, null); Spacer(Modifier.width(6.dp)); Text("Start") }
                        Button(
                            onClick = e::stopRecording, enabled = rec,
                            colors = ButtonDefaults.buttonColors(containerColor = Pya.red, contentColor = Pya.bg),
                        ) { Icon(Icons.Default.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop") }
                    }
                    Spacer(Modifier.height(8.dp))
                    when {
                        rec -> { Text("● recording", color = Pya.red); LinearProgressIndicator({ (lvl * 3).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp)) }
                        busy != null -> { Text(busy!!); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp)) }
                        speech.status != ModelStatus.LOADED -> Text("Load the speech model first", color = Pya.muted)
                        else -> Text("idle", color = Pya.muted)
                    }
                }
            }
        }
        item { Text("Last transcripts", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
        if (transcripts.isEmpty()) item { Text("none yet", color = Pya.muted) }
        items(transcripts, key = { it.id }) { t ->
            Card {
                Column(Modifier.padding(12.dp).fillMaxWidth()) {
                    Text("${fmtTime(t.ts)} · %.1f s audio · %d ms".format(t.audioSec, t.decodeMs), fontSize = 11.sp, color = Pya.muted)
                    SelectionContainer { Text(t.text, Modifier.padding(vertical = 4.dp)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        var copied by remember { mutableStateOf(false) }
                        OutlinedButton({ e.copy(t.text); copied = true }) { Text(if (copied) "Copied" else "Copy") }
                        OutlinedButton({ e.speak(t.text) }, enabled = tts.status == ModelStatus.LOADED && busy == null) { Text("Speak") }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ResourceCard(e: Engine) {
    val r by e.res.collectAsState()
    val hist = remember { mutableStateListOf<Float>() }
    LaunchedEffect(r) { hist += r.cpuPct; while (hist.size > 60) hist.removeAt(0) }
    var open by rememberSaveable { mutableStateOf(true) }
    Card {
        Column(Modifier.padding(14.dp).fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                Text("Resources", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("CPU %.0f%% · %d MB".format(r.cpuPct, r.pssMb), fontSize = 12.sp, color = Pya.muted)
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (open) {
                Spacer(Modifier.height(8.dp))
                Meter("App CPU (${r.cores} cores)", r.cpuPct / 100f, "%.0f%%".format(r.cpuPct))
                // 60 s CPU sparkline
                Row(Modifier.fillMaxWidth().height(28.dp).padding(vertical = 2.dp), verticalAlignment = Alignment.Bottom) {
                    hist.forEach { v -> Box(Modifier.weight(1f).fillMaxHeight((v / 100f).coerceIn(0.03f, 1f)).padding(horizontal = 0.5.dp).background(Pya.accent2)) }
                    repeat(60 - hist.size) { Spacer(Modifier.weight(1f)) }
                }
                Meter("App memory (PSS)", r.pssMb / r.sysTotalMb.coerceAtLeast(1).toFloat(), "${r.pssMb} MB · native ${r.nativeMb} MB")
                val used = r.sysTotalMb - r.sysAvailMb
                Meter("Device RAM", used / r.sysTotalMb.coerceAtLeast(1).toFloat(), "${r.sysAvailMb} MB free of ${r.sysTotalMb}" + if (r.lowMem) " · LOW" else "")
                Spacer(Modifier.height(4.dp))
                val thermal = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(r.thermal) { "?" }
                Text(
                    "Battery ${r.batteryPct}%" + (if (r.charging) " ⚡" else "") + " · %.1f °C".format(r.batteryTempC) +
                        " · thermal $thermal" + (if (r.powerSave) " · power saver" else "") + " · threads ${r.threads}",
                    fontSize = 12.sp, color = if (r.thermal >= 2) Pya.orange else Pya.muted,
                )
            }
        }
    }
}

@Composable
private fun Meter(label: String, frac: Float, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 12.sp, modifier = Modifier.weight(1f)); Text(value, fontSize = 12.sp, color = Pya.muted)
    }
    val f = frac.coerceIn(0f, 1f)
    LinearProgressIndicator(
        { f }, Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp).height(6.dp),
        color = when { f > 0.85f -> Pya.red; f > 0.6f -> Pya.orange; else -> Pya.accent },
    )
}

@Composable
private fun ModelRow(name: String, s: ModelState, load: () -> Unit, unload: () -> Unit) {
    val dot = when (s.status) {
        ModelStatus.LOADED -> Pya.accent; ModelStatus.LOADING -> Pya.orange
        ModelStatus.ERROR -> Pya.red; ModelStatus.MISSING -> Pya.dim; ModelStatus.UNLOADED -> Pya.line2
    }
    Card {
        Row(Modifier.padding(14.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(dot, RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("$name · ${s.status.name.lowercase()}", fontWeight = FontWeight.Bold)
                Text(s.detail + (s.loadMs?.let { " · loaded in $it ms" } ?: ""), fontSize = 12.sp, color = Pya.muted)
            }
            when (s.status) {
                ModelStatus.LOADED -> OutlinedButton(unload) { Text("Unload") }
                ModelStatus.LOADING -> CircularProgressIndicator(Modifier.size(24.dp))
                ModelStatus.MISSING -> {}
                else -> Button(load) { Text("Load") }
            }
        }
    }
}

// ---------------------------------------------------------------- logs

private val windows = listOf<Pair<String, Long?>>("All" to null, "15 min" to 15 * 60_000L, "1 h" to 3_600_000L, "24 h" to 86_400_000L, "7 d" to 7 * 86_400_000L)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogsPage(app: DictateApp) {
    val store = app.store
    val rev by store.rev.collectAsState()
    var filter by remember { mutableStateOf(LogFilter(sessions = setOf(store.session))) }
    var showFilters by rememberSaveable { mutableStateOf(true) }
    val sessions = remember(rev) { store.sessions() }
    val rows = remember(rev, filter) { store.query(filter) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        OutlinedTextField(
            filter.text, { filter = filter.copy(text = it) }, Modifier.fillMaxWidth(),
            placeholder = { Text("search messages") }, leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (filter.text.isNotEmpty()) IconButton({ filter = filter.copy(text = "") }) { Icon(Icons.Default.Clear, "clear") } },
            singleLine = true,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ showFilters = !showFilters }) {
                Icon(if (showFilters) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null); Text(if (showFilters) "Hide filters" else "Filters")
            }
            Spacer(Modifier.weight(1f))
            Text("${rows.size}${if (rows.size == filter.limit) "+" else ""} rows", fontSize = 12.sp, color = Pya.muted)
            IconButton({ filter = filter.copy(newestFirst = !filter.newestFirst) }) {
                Icon(if (filter.newestFirst) Icons.Default.ArrowDownward else Icons.Default.ArrowUpward, "sort")
            }
            IconButton({ filter = LogFilter(sessions = setOf(store.session)) }) { Icon(Icons.Default.RestartAlt, "reset filters") }
            IconButton({ confirmClear = true }) { Icon(Icons.Default.DeleteSweep, "clear logs") }
        }
        if (showFilters) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Label("Session (app launch)")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(filter.sessions.isEmpty(), { filter = filter.copy(sessions = emptySet()) }, { Text("All") })
                    sessions.forEach { s ->
                        val on = s.id in filter.sessions
                        FilterChip(on, {
                            filter = filter.copy(sessions = if (on) filter.sessions - s.id else filter.sessions + s.id)
                        }, { Text((if (s.id == store.session) "now · " else "") + fmtFull(s.startedAt) + " (${s.count})") })
                    }
                }
                Label("Level")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Level.entries.forEach { l ->
                        val on = l in filter.levels
                        FilterChip(on, { filter = filter.copy(levels = if (on) filter.levels - l else filter.levels + l) }, { Text(l.name) },
                            leadingIcon = { Box(Modifier.size(8.dp).background(levelColor(l), RoundedCornerShape(4.dp))) })
                    }
                    AssistChip({ filter = filter.copy(levels = setOf(Level.WARN, Level.ERROR)) }, { Text("problems only") })
                }
                Label("Source")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Source.entries.forEach { s ->
                        val on = s in filter.sources
                        FilterChip(on, { filter = filter.copy(sources = if (on) filter.sources - s else filter.sources + s) }, { Text(s.name) })
                    }
                }
                Label("Time window")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    windows.forEach { (n, ms) -> FilterChip(filter.sinceMs == ms, { filter = filter.copy(sinceMs = ms) }, { Text(n) }) }
                }
                Label("Max rows")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(100, 500, 2000, 10000).forEach { n -> FilterChip(filter.limit == n, { filter = filter.copy(limit = n) }, { Text("$n") }) }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            var lastSession = -1L
            rows.forEach { r ->
                if (r.session != lastSession) {
                    lastSession = r.session
                    item(key = "s${r.session}-${r.id}") {
                        Text("── launch ${fmtFull(r.session)} ──", Modifier.fillMaxWidth().padding(vertical = 6.dp), color = Pya.blue, fontSize = 12.sp)
                    }
                }
                item(key = r.id) { LogRow(r) }
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        confirmButton = { TextButton({ store.clearLogs(); confirmClear = false }) { Text("Delete all") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } },
        title = { Text("Clear all logs?") }, text = { Text("Deletes every log row from every session. Transcripts are kept.") },
    )
}

@Composable
private fun Label(t: String) = Text(t, fontSize = 11.sp, color = Pya.muted, modifier = Modifier.padding(top = 4.dp))

@Composable
private fun LogRow(r: LogEntry) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 3.dp)) {
        Text(fmtTimeMs(r.ts), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Pya.muted)
        Spacer(Modifier.width(6.dp))
        Text(r.level.name.take(1), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = levelColor(r.level), fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(6.dp))
        Text(r.source.name.padEnd(6), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Pya.muted)
        Spacer(Modifier.width(6.dp))
        SelectionContainer {
            Text(r.msg, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = if (open) Int.MAX_VALUE else 2)
        }
    }
}

private fun levelColor(l: Level) = when (l) {
    Level.DEBUG -> Pya.dim; Level.INFO -> Pya.accent2; Level.WARN -> Pya.orange; Level.ERROR -> Pya.red
}

private fun fmtTime(t: Long) = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(t))
private fun fmtTimeMs(t: Long) = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(t))
private fun fmtFull(t: Long) = SimpleDateFormat("MMM d HH:mm:ss", Locale.US).format(Date(t))
