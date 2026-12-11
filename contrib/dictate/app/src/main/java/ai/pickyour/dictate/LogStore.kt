package ai.pickyour.dictate

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Level { DEBUG, INFO, WARN, ERROR }
enum class Source { APP, SPEECH, TTS, AUDIO, UI }

data class LogEntry(
    val id: Long, val ts: Long, val session: Long,
    val level: Level, val source: Source, val msg: String,
)

data class Session(val id: Long, val startedAt: Long, val device: String, val count: Int)

data class Transcript(val id: Long, val ts: Long, val session: Long, val text: String, val audioSec: Float, val decodeMs: Long)

data class LogFilter(
    val sessions: Set<Long> = emptySet(),          // empty = all
    val levels: Set<Level> = Level.entries.toSet(),
    val sources: Set<Source> = Source.entries.toSet(),
    val text: String = "",
    val sinceMs: Long? = null,                     // window relative to now
    val newestFirst: Boolean = true,
    val limit: Int = 500,
)

/** SQLite-backed log + transcript store. One row in `sessions` per app launch. */
class LogStore(ctx: Context) : SQLiteOpenHelper(ctx, "dictate.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sessions(id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, device TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE logs(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, session INTEGER NOT NULL," +
                " level INTEGER NOT NULL, source INTEGER NOT NULL, msg TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX logs_ts ON logs(ts)")
        db.execSQL("CREATE INDEX logs_session ON logs(session)")
        db.execSQL(
            "CREATE TABLE transcripts(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, session INTEGER NOT NULL," +
                " text TEXT NOT NULL, audio_sec REAL NOT NULL, decode_ms INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}

    val session: Long = System.currentTimeMillis()

    /** Bumped on every write so the log screen can re-query. */
    private val _rev = MutableStateFlow(0L)
    val rev: StateFlow<Long> = _rev

    init {
        writableDatabase.insert("sessions", null, ContentValues().apply {
            put("id", session); put("started_at", session)
            put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}")
        })
    }

    fun log(level: Level, source: Source, msg: String) {
        writableDatabase.insert("logs", null, ContentValues().apply {
            put("ts", System.currentTimeMillis()); put("session", session)
            put("level", level.ordinal); put("source", source.ordinal); put("msg", msg)
        })
        android.util.Log.println(
            when (level) { Level.DEBUG -> 3; Level.INFO -> 4; Level.WARN -> 5; Level.ERROR -> 6 },
            "dictate/${source.name}", msg,
        )
        _rev.value++
    }

    fun addTranscript(text: String, audioSec: Float, decodeMs: Long) {
        writableDatabase.insert("transcripts", null, ContentValues().apply {
            put("ts", System.currentTimeMillis()); put("session", session)
            put("text", text); put("audio_sec", audioSec); put("decode_ms", decodeMs)
        })
        _rev.value++
    }

    fun transcripts(limit: Int = 10): List<Transcript> =
        readableDatabase.rawQuery("SELECT id,ts,session,text,audio_sec,decode_ms FROM transcripts ORDER BY id DESC LIMIT ?", arrayOf("$limit")).use { c ->
            buildList { while (c.moveToNext()) add(Transcript(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3), c.getFloat(4), c.getLong(5))) }
        }

    fun sessions(): List<Session> =
        readableDatabase.rawQuery(
            "SELECT s.id, s.started_at, s.device, (SELECT COUNT(*) FROM logs l WHERE l.session = s.id) FROM sessions s ORDER BY s.id DESC",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(Session(c.getLong(0), c.getLong(1), c.getString(2), c.getInt(3))) } }

    fun query(f: LogFilter): List<LogEntry> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (f.sessions.isNotEmpty()) where += "session IN (${f.sessions.joinToString(",")})"
        where += "level IN (${f.levels.joinToString(",") { "${it.ordinal}" }.ifEmpty { "-1" }})"
        where += "source IN (${f.sources.joinToString(",") { "${it.ordinal}" }.ifEmpty { "-1" }})"
        if (f.text.isNotBlank()) { where += "msg LIKE ? ESCAPE '\\'"; args += "%" + f.text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%" }
        f.sinceMs?.let { where += "ts >= ?"; args += "${System.currentTimeMillis() - it}" }
        val sql = "SELECT id,ts,session,level,source,msg FROM logs WHERE ${where.joinToString(" AND ")} " +
            "ORDER BY id ${if (f.newestFirst) "DESC" else "ASC"} LIMIT ${f.limit}"
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    LogEntry(c.getLong(0), c.getLong(1), c.getLong(2), Level.entries[c.getInt(3)], Source.entries[c.getInt(4)], c.getString(5))
                )
            }
        }
    }

    fun clearLogs() { writableDatabase.delete("logs", null, null); _rev.value++ }
}
