package app.cove

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class CoveApp : Application() {
    val downloads by lazy { Downloads(this) }
    val engine by lazy { Engine(this) }
}

enum class Media(val title: String) { ALL("All media"), IMAGES("Images"), VIDEOS("Videos") }
enum class Backend(val title: String) { AUTO("Auto"), GALLERY("gallery-dl"), VIDEO("yt-dlp") }
data class Options(
    val media: Media = Media.ALL, val limit: Int = 0, val bySite: Boolean = true,
    val backend: Backend = Backend.AUTO
) {
    val summary get() = media.title + "  ·  " + when (limit) {
        0 -> "No limit"
        1 -> "1 file"
        else -> "$limit files max"
    }
}

enum class Phase(val title: String) {
    QUEUED("Queued"), RUNNING("Downloading"), STOPPING("Stopping"),
    COMPLETE("Completed"), FAILED("Failed"), CANCELLED("Cancelled");

    val active get() = this == QUEUED || this == RUNNING || this == STOPPING
}

data class Transfer(
    val id: Long, val url: String, val options: Options,
    val created: Long = System.currentTimeMillis(), val phase: Phase = Phase.QUEUED,
    val reason: String = "", val count: Int = 0, val cover: String = "",
    val bytes: Long = 0, val total: Long = 0
) {
    val host = URI(url).host.lowercase().removePrefix("www.")
    val directory = "Download/Cove/" + if (options.bySite) host.take(100) + "/" else ""
    val fileCount get() = if (count == 1) "1 file" else "$count files"
    val fraction get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null
}

data class SavedFile(val uri: String, val name: String, val type: String)

fun extractLink(text: String): String? {
    val match = Regex("""(?i)https?://[^\s<>"']+""").find(text)?.value ?: return null
    val url = match.trimEnd('.', ',', '!', ';').let {
        if (it.endsWith(")") && '(' !in it) it.dropLast(1) else it
    }
    return runCatching {
        val uri = URI(url)
        require(!uri.host.isNullOrBlank() && uri.userInfo == null && uri.port <= 65535)
        require(uri.host.length <= 253 && url.length <= 8192)
        uri.toASCIIString().replaceFirst(uri.scheme, uri.scheme.lowercase())
    }.getOrNull()
}

private class HistoryDb(context: Context) : SQLiteOpenHelper(context, "downloads.db", null, 2) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE transfers(
            id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT, created INTEGER, media TEXT,
            maximum INTEGER, bySite INTEGER, phase TEXT, reason TEXT DEFAULT '',
            backend TEXT NOT NULL DEFAULT 'GALLERY')""")
        db.execSQL("""CREATE TABLE files(id INTEGER PRIMARY KEY,
            task INTEGER REFERENCES transfers(id) ON DELETE CASCADE, uri TEXT, name TEXT, type TEXT)""")
        db.execSQL("CREATE INDEX files_by_task ON files(task)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE transfers ADD COLUMN backend TEXT NOT NULL DEFAULT 'GALLERY'")
        }
    }
}

/** Only durable transitions and completed files go to SQLite. Byte progress stays in memory. */
class Downloads(context: Context) : AutoCloseable {
    private val db = HistoryDb(context).writableDatabase
    private val rows = MutableStateFlow<List<Transfer>>(emptyList())
    val items = rows.asStateFlow()

    init {
        db.execSQL("""UPDATE transfers SET phase='FAILED', reason='Interrupted. Retry to start again.'
            WHERE phase IN ('RUNNING','QUEUED','STOPPING')""")
        rows.value = db.rawQuery("""SELECT t.id, url, created, media, maximum, bySite, phase, reason,
            (SELECT count(*) FROM files WHERE task=t.id),
            (SELECT uri FROM files WHERE task=t.id ORDER BY id LIMIT 1), backend
            FROM transfers t ORDER BY t.id DESC""", null).use { c ->
            buildList {
                while (c.moveToNext()) add(Transfer(
                    c.getLong(0), c.getString(1),
                    Options(Media.valueOf(c.getString(3)), c.getInt(4), c.getInt(5) != 0,
                        Backend.valueOf(c.getString(10))),
                    c.getLong(2), Phase.valueOf(c.getString(6)), c.getString(7),
                    c.getInt(8), c.getString(9).orEmpty()
                ))
            }
        }
    }

    @Synchronized fun add(url: String, options: Options): Transfer {
        val now = System.currentTimeMillis()
        val id = db.insertOrThrow("transfers", null, ContentValues().apply {
            put("url", url)
            put("created", now)
            put("media", options.media.name)
            put("maximum", options.limit)
            put("bySite", options.bySite)
            put("backend", options.backend.name)
            put("phase", Phase.QUEUED.name)
        })
        val item = Transfer(id, url, options, now)
        rows.value = listOf(item) + rows.value
        return item
    }

    fun find(id: Long) = rows.value.firstOrNull { it.id == id }

    override fun close() = db.close()

    private fun replace(entry: Transfer) {
        rows.value = rows.value.map { if (it.id == entry.id) entry else it }
    }

    @Synchronized fun transition(id: Long, phase: Phase, reason: String = "") {
        val item = find(id) ?: return
        if (!item.phase.active) return
        db.update("transfers", ContentValues().apply {
            put("phase", phase.name)
            put("reason", reason)
        }, "id=?", arrayOf(id.toString()))
        replace(item.copy(phase = phase, reason = reason, bytes = 0, total = 0))
    }

    @Synchronized fun cancel(id: Long) {
        when (find(id)?.phase) {
            Phase.QUEUED -> transition(id, Phase.CANCELLED)
            Phase.RUNNING -> transition(id, Phase.STOPPING)
            else -> Unit
        }
    }

    @Synchronized fun progress(id: Long, bytes: Long, total: Long) {
        val item = find(id) ?: return
        if (item.phase == Phase.RUNNING) replace(item.copy(bytes = bytes, total = total))
    }

    @Synchronized fun saved(id: Long, file: SavedFile) {
        val item = find(id) ?: return
        db.insertOrThrow("files", null, ContentValues().apply {
            put("task", id)
            put("uri", file.uri)
            put("name", file.name)
            put("type", file.type)
        })
        replace(item.copy(count = item.count + 1, cover = item.cover.ifEmpty { file.uri },
            bytes = 0, total = 0))
    }

    fun files(id: Long): List<SavedFile> = db.rawQuery(
        "SELECT uri,name,type FROM files WHERE task=? ORDER BY id", arrayOf(id.toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(SavedFile(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
        }
    }

    @Synchronized fun forget(id: Long) {
        if (find(id)?.phase?.active != false) return
        db.delete("transfers", "id=?", arrayOf(id.toString()))
        rows.value = rows.value.filterNot { it.id == id }
    }

    @Synchronized fun clearFinished() {
        val finished = Phase.entries.filterNot { it.active }.map { it.name }.toTypedArray()
        val placeholders = finished.joinToString(",") { "?" }
        db.delete("transfers", "phase IN ($placeholders)", finished)
        rows.value = rows.value.filter { it.phase.active }
    }
}
