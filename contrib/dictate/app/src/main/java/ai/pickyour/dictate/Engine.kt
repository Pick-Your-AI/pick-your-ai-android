package ai.pickyour.dictate

import android.annotation.SuppressLint
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Debug
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

enum class ModelStatus { MISSING, UNLOADED, LOADING, LOADED, ERROR }

data class Resources(
    val pssMb: Long = 0, val nativeMb: Long = 0, val sysAvailMb: Long = 0, val sysTotalMb: Long = 0, val lowMem: Boolean = false,
    val cpuPct: Float = 0f, val cores: Int = 0, val threads: Int = 0,
    val batteryPct: Int = -1, val batteryTempC: Float = 0f, val charging: Boolean = false,
    val thermal: Int = 0, val powerSave: Boolean = false,
)

data class ModelState(val status: ModelStatus, val detail: String = "", val loadMs: Long? = null)

class DictateApp : Application() {
    lateinit var store: LogStore
    lateinit var engine: Engine
    override fun onCreate() {
        super.onCreate()
        store = LogStore(this)
        engine = Engine(this, store)
        store.log(Level.INFO, Source.APP, "session start ${store.session} (${android.os.Build.MODEL}, ${Runtime.getRuntime().availableProcessors()} cores)")
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            store.log(Level.ERROR, Source.APP, "crash in ${t.name}: ${e.stackTraceToString().take(4000)}")
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
}

/**
 * Owns both models and the recorder. Everything heavy runs on [io]; UI reads the StateFlows.
 * Models live in <external files>/models/<dir> and are pushed with scripts/push-models.sh.
 */
class Engine(private val ctx: Context, private val store: LogStore) {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val modelsDir: File = File(ctx.getExternalFilesDir(null), "models")
    private val asrDir get() = File(modelsDir, ASR_DIR)
    private val ttsDir get() = File(modelsDir, TTS_DIR)

    private val _speech = MutableStateFlow(ModelState(ModelStatus.UNLOADED))
    val speech: StateFlow<ModelState> = _speech
    private val _tts = MutableStateFlow(ModelState(ModelStatus.UNLOADED))
    val tts: StateFlow<ModelState> = _tts
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level
    private val _memMb = MutableStateFlow(0L)
    val memMb: StateFlow<Long> = _memMb
    private val _res = MutableStateFlow(Resources())
    val res: StateFlow<Resources> = _res
    private var lastCpu = 0L; private var lastWall = 0L

    private var recognizer: OfflineRecognizer? = null
    private var kokoro: OfflineTts? = null
    private var recordJob: Job? = null
    private var playing: AudioTrack? = null

    init {
        modelsDir.mkdirs()
        refreshPresence()
        io.launch { while (isActive) { _memMb.value = memInfo(); _res.value = sample(); delay(1000) } }
    }

    private fun sample(): Resources {
        val mi = Debug.MemoryInfo(); Debug.getMemoryInfo(mi)
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val sys = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // process CPU: utime+stime from /proc/self/stat (clock ticks, 100 Hz)
        val cpuPct = runCatching {
            val f = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
            val ticks = f[11].toLong() + f[12].toLong()
            val now = android.os.SystemClock.elapsedRealtime()
            val pct = if (lastWall == 0L) 0f else (ticks - lastCpu) * 10f * 100f / (now - lastWall) / Runtime.getRuntime().availableProcessors()
            lastCpu = ticks; lastWall = now; pct
        }.getOrDefault(0f)
        val bat = ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        return Resources(
            pssMb = mi.totalPss / 1024L, nativeMb = Debug.getNativeHeapAllocatedSize() / 1048576L,
            sysAvailMb = sys.availMem / 1048576L, sysTotalMb = sys.totalMem / 1048576L, lowMem = sys.lowMemory,
            cpuPct = cpuPct, cores = Runtime.getRuntime().availableProcessors(), threads = Thread.activeCount(),
            batteryPct = bat?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1,
            batteryTempC = (bat?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f,
            charging = (bat?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            thermal = if (android.os.Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else 0,
            powerSave = pm.isPowerSaveMode,
        )
    }

    private fun memInfo(): Long {
        val mi = Debug.MemoryInfo(); Debug.getMemoryInfo(mi)
        return mi.totalPss / 1024L
    }

    fun refreshPresence() {
        if (recognizer == null) _speech.value =
            if (File(asrDir, "encoder.int8.onnx").exists()) ModelState(ModelStatus.UNLOADED, "Parakeet TDT 0.6B v2 int8")
            else ModelState(ModelStatus.MISSING, "push to ${asrDir.path}")
        if (kokoro == null) _tts.value =
            if (File(ttsDir, "model.int8.onnx").exists()) ModelState(ModelStatus.UNLOADED, "Kokoro 82M int8 v1.1 (us-en)")
            else ModelState(ModelStatus.MISSING, "push to ${ttsDir.path}")
    }

    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    fun loadSpeech() = io.launch {
        if (recognizer != null || _speech.value.status == ModelStatus.LOADING) return@launch
        _speech.value = ModelState(ModelStatus.LOADING, "loading…")
        store.log(Level.INFO, Source.SPEECH, "load start ($threads threads)")
        val t0 = System.currentTimeMillis()
        try {
            val d = asrDir.path
            val cfg = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = "$d/encoder.int8.onnx", decoder = "$d/decoder.int8.onnx", joiner = "$d/joiner.int8.onnx",
                    ),
                    tokens = "$d/tokens.txt", modelType = "nemo_transducer", numThreads = threads,
                ),
            )
            recognizer = OfflineRecognizer(null, cfg)
            val ms = System.currentTimeMillis() - t0
            _speech.value = ModelState(ModelStatus.LOADED, "Parakeet TDT 0.6B v2 int8", ms)
            store.log(Level.INFO, Source.SPEECH, "loaded in $ms ms, PSS ${memInfo()} MB")
        } catch (e: Throwable) {
            _speech.value = ModelState(ModelStatus.ERROR, e.message ?: e.javaClass.simpleName)
            store.log(Level.ERROR, Source.SPEECH, "load failed: ${e.stackTraceToString().take(2000)}")
        }
    }

    fun unloadSpeech() = io.launch {
        if (_recording.value) stopRecording()
        recognizer?.release(); recognizer = null
        System.gc()
        store.log(Level.INFO, Source.SPEECH, "unloaded, PSS ${memInfo()} MB")
        refreshPresence()
    }

    fun loadTts() = io.launch {
        if (kokoro != null || _tts.value.status == ModelStatus.LOADING) return@launch
        _tts.value = ModelState(ModelStatus.LOADING, "loading…")
        store.log(Level.INFO, Source.TTS, "load start")
        val t0 = System.currentTimeMillis()
        try {
            val d = ttsDir.path
            val cfg = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = "$d/model.int8.onnx", voices = "$d/voices.bin", tokens = "$d/tokens.txt", lexicon = "$d/lexicon-us-en.txt",
                    ),
                    numThreads = threads,
                ),
            )
            kokoro = OfflineTts(null, cfg)
            val ms = System.currentTimeMillis() - t0
            _tts.value = ModelState(ModelStatus.LOADED, "Kokoro 82M int8 v1.1 (us-en), ${kokoro!!.numSpeakers()} voices", ms)
            store.log(Level.INFO, Source.TTS, "loaded in $ms ms, PSS ${memInfo()} MB")
        } catch (e: Throwable) {
            _tts.value = ModelState(ModelStatus.ERROR, e.message ?: e.javaClass.simpleName)
            store.log(Level.ERROR, Source.TTS, "load failed: ${e.stackTraceToString().take(2000)}")
        }
    }

    fun unloadTts() = io.launch {
        playing?.stop(); playing?.release(); playing = null
        kokoro?.release(); kokoro = null
        System.gc()
        store.log(Level.INFO, Source.TTS, "unloaded, PSS ${memInfo()} MB")
        refreshPresence()
    }

    @SuppressLint("MissingPermission") // checked by the UI before calling
    fun startRecording() {
        if (_recording.value) return
        if (recognizer == null) { store.log(Level.WARN, Source.AUDIO, "start pressed but speech model not loaded"); return }
        _recording.value = true
        recordJob = io.launch {
            val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, min * 4)
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                store.log(Level.ERROR, Source.AUDIO, "AudioRecord init failed"); _recording.value = false; return@launch
            }
            val chunks = ArrayList<FloatArray>()
            val buf = FloatArray(SR / 10)
            rec.startRecording()
            store.log(Level.INFO, Source.AUDIO, "recording started")
            try {
                while (isActive && _recording.value) {
                    val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                    if (n > 0) {
                        chunks += buf.copyOf(n)
                        var peak = 0f; for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[i]))
                        _level.value = peak
                    }
                }
            } finally { rec.stop(); rec.release(); _level.value = 0f }
            val total = chunks.sumOf { it.size }
            val audio = FloatArray(total).also { var o = 0; for (c in chunks) { c.copyInto(it, o); o += c.size } }
            val sec = total / SR.toFloat()
            store.log(Level.INFO, Source.AUDIO, "recording stopped, %.1f s".format(sec))
            if (sec < 0.3f) { store.log(Level.WARN, Source.SPEECH, "clip too short, skipped"); return@launch }
            transcribe(audio, sec)
        }
    }

    fun stopRecording() { _recording.value = false }

    /** Debug builds only: run a 16-bit mono PCM WAV through the same decode path as the mic. */
    fun transcribeWav(path: String) = io.launch {
        try {
            val b = java.nio.ByteBuffer.wrap(File(path).readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var p = 12; var sr = SR; var data: FloatArray? = null
            while (p + 8 <= b.limit()) {
                val id = String(ByteArray(4) { b.get(p + it) }); val len = b.getInt(p + 4)
                if (id == "fmt ") sr = b.getInt(p + 12)
                if (id == "data") data = FloatArray(len / 2) { b.getShort(p + 8 + it * 2) / 32768f }
                p += 8 + len + (len and 1)
            }
            val a = data ?: error("no data chunk")
            if (sr != SR) error("wav is $sr Hz, need $SR")
            store.log(Level.INFO, Source.AUDIO, "debug wav $path")
            transcribe(a, a.size / SR.toFloat())
        } catch (e: Throwable) { store.log(Level.ERROR, Source.AUDIO, "wav failed: $e") }
    }

    private fun transcribe(audio: FloatArray, sec: Float) {
        val r = recognizer ?: run { store.log(Level.WARN, Source.SPEECH, "model unloaded before decode"); return }
        _busy.value = "transcribing %.1f s…".format(sec)
        try {
            val t0 = System.currentTimeMillis()
            val s = r.createStream()
            s.acceptWaveform(audio, SR)
            r.decode(s)
            val text = r.getResult(s).text.trim()
            s.release()
            val ms = System.currentTimeMillis() - t0
            store.log(Level.INFO, Source.SPEECH, "decoded %.1f s in %d ms (RTF %.2f): %s".format(sec, ms, ms / 1000f / sec, text.take(200)))
            if (text.isNotEmpty()) { store.addTranscript(text, sec, ms); copy(text) }
        } catch (e: Throwable) {
            store.log(Level.ERROR, Source.SPEECH, "decode failed: ${e.stackTraceToString().take(2000)}")
        } finally { _busy.value = null }
    }

    fun copy(text: String) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("dictation", text))
        store.log(Level.DEBUG, Source.UI, "copied ${text.length} chars")
    }

    fun speak(text: String, speaker: Int = 0, speed: Float = 1f) = io.launch {
        val t = kokoro ?: run { store.log(Level.WARN, Source.TTS, "speak pressed but Kokoro not loaded"); return@launch }
        _busy.value = "speaking…"
        try {
            val t0 = System.currentTimeMillis()
            val a = t.generate(text, speaker, speed)
            val ms = System.currentTimeMillis() - t0
            val sec = a.samples.size / a.sampleRate.toFloat()
            store.log(Level.INFO, Source.TTS, "generated %.1f s audio in %d ms (RTF %.2f)".format(sec, ms, ms / 1000f / sec))
            a.save(File(ctx.cacheDir, "last_tts.wav").path)
            playing?.release()
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(a.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(a.samples.size * 4).build()
            track.write(a.samples, 0, a.samples.size, AudioTrack.WRITE_BLOCKING)
            track.play(); playing = track
        } catch (e: Throwable) {
            store.log(Level.ERROR, Source.TTS, "speak failed: ${e.stackTraceToString().take(2000)}")
        } finally { _busy.value = null }
    }

    companion object {
        const val SR = 16000
        const val ASR_DIR = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8"
        const val TTS_DIR = "kokoro-int8-multi-lang-v1_1"
    }
}
