package app.cove

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class CoveApp : Application() {
    private val downloadStore = lazy { Downloads(this) }
    val downloads by downloadStore
    val library get() = downloads.library
    val subscriptions by lazy { Subscriptions(this) }
    override fun onCreate() {
        super.onCreate()
        clearRetiredCredentials()
        Maintenance.schedule(this)
    }
    val engine by lazy { Engine(this) }
    val runner by lazy { TransferRunner(this) }

    // Hosted Android runtimes can tear down an Application without ending the process.
    override fun onTerminate() {
        if (downloadStore.isInitialized()) downloads.close()
        super.onTerminate()
    }
}

internal fun Context.clearRetiredCredentials() {
    // Delete the old provider token, including interrupted AtomicFile writes.
    val file = File(noBackupFilesDir, "cyberdrop.json")
    android.util.AtomicFile(file).delete()
    File(file.path + ".new").delete()
}

enum class Media(val title: String) { ALL("All media"), IMAGES("Images"), VIDEOS("Videos") }
enum class Backend(val title: String) {
    AUTO("Auto"), GALLERY("gallery-dl"), VIDEO("yt-dlp"), STREAMLINK("Streamlink")
}
enum class Quality(val title: String) {
    BEST("Best video"), HD("Up to 1080p"), SD("Up to 720p"), AUDIO("Audio only")
}
const val MAX_RECORD_MINUTES = 360
enum class StreamKind { MUXED, VIDEO, AUDIO }

data class StreamChoice(val id: String, val kind: StreamKind, val label: String) {
    fun json() = JSONObject().put("id", id).put("kind", kind.name).put("label", label)

    companion object {
        fun read(value: JSONObject) = StreamChoice(
            value.getString("id"), StreamKind.valueOf(value.getString("kind")), value.getString("label"))
    }
}

data class Options(
    val media: Media = Media.ALL, val limit: Int = 0, val bySite: Boolean = true,
    val backend: Backend = Backend.AUTO, val destination: String = "",
    val quality: Quality = Quality.BEST, val subtitles: String = "",
    val skipExisting: Boolean = true, val unmetered: Boolean = false,
    val cbz: Boolean = false, val selected: Set<String> = emptySet(),
    val stream: StreamChoice? = null, val aria2: Boolean = false,
    val recording: Boolean = false, val recordSeconds: Int = 0, val segmentSeconds: Int = 0,
    val archiveMode: Boolean = false, val deduplicate: Boolean = false,
    val pattern: String = "", val folderPattern: String = "", val scheduled: Int = 0,
    val retired: Boolean = false
) {
    val isRecording get() = backend == Backend.STREAMLINK && recording
    val isWebSnapshot get() = scheduled == -1
    val canRetry get() = !retired && !isWebSnapshot
    internal val backendKey get() = if (retired) "REMOVED" else backend.name
    val summary get() = (stream?.label ?: when {
        cbz -> "Comic archive"
        backend == Backend.VIDEO || backend == Backend.STREAMLINK -> quality.title
        else -> media.title
    }) + "  ·  " + when {
        isRecording && recordSeconds > 0 -> "Record for ${recordSeconds / 60} min"
        isRecording -> "Record until stopped"
        selected.isNotEmpty() -> "${selected.size} selected"
        limit == 0 -> "No limit"
        limit == 1 -> "1 file"
        else -> "$limit files max"
    } + if (aria2) "  ·  aria2" else ""

    fun json() = JSONObject()
        .put("media", media.name).put("limit", limit).put("bySite", bySite)
        .put("backend", backendKey)
        .put("destination", destination).put("quality", quality.name).put("subtitles", subtitles)
        .put("skipExisting", skipExisting).put("unmetered", unmetered)
        .put("cbz", cbz).put("selected", JSONArray(selected.toList())).put("stream", stream?.json())
        .put("archiveMode", archiveMode).put("deduplicate", deduplicate)
        .put("pattern", pattern).put("folderPattern", folderPattern).put("scheduled", scheduled)
        .put("aria2", aria2).apply {
            if (isRecording) put("recording", true).put("recordSeconds", recordSeconds).put("segmentSeconds", segmentSeconds)
        }

    companion object {
        // New links can use Auto. Historical links must never switch engines implicitly.
        fun readDefaults(encoded: String) = read(encoded).let {
            if (it.retired) it.copy(retired = false, selected = emptySet(), stream = null) else it
        }

        fun read(encoded: String): Options {
            val data = JSONObject(encoded)
            val name = data.optString("backend", Backend.AUTO.name)
            val engine = Backend.entries.find { it.name == name }
            val selected = data.optJSONArray("selected")
            return Options(
                Media.valueOf(data.optString("media", Media.ALL.name)), data.optInt("limit"),
                data.optBoolean("bySite", true), engine ?: Backend.AUTO,
                data.optString("destination"), Quality.valueOf(data.optString("quality", Quality.BEST.name)),
                data.optString("subtitles"), data.optBoolean("skipExisting", true),
                data.optBoolean("unmetered"), data.optBoolean("cbz"),
                if (selected == null) emptySet() else (0 until selected.length()).mapTo(linkedSetOf()) {
                    selected.getString(it)
                },
                data.optJSONObject("stream")?.let(StreamChoice::read),
                data.optBoolean("aria2"), data.optBoolean("recording"),
                data.optInt("recordSeconds").coerceIn(0, MAX_RECORD_MINUTES * 60),
                data.optInt("segmentSeconds").coerceIn(0, MAX_RECORD_MINUTES * 60),
                data.optBoolean("archiveMode"), data.optBoolean("deduplicate"),
                data.optString("pattern").take(100), data.optString("folderPattern").take(100),
                data.optInt("scheduled"), retired = engine == null
            )
        }
    }
}

enum class Phase(val title: String) {
    QUEUED("Queued"), RUNNING("Downloading"), FINISHING("Saving recording"), STOPPING("Stopping"),
    COMPLETE("Completed"), FAILED("Failed"), CANCELLED("Cancelled");

    val active get() = this == QUEUED || this == RUNNING || this == FINISHING || this == STOPPING
    val attention get() = when (this) {
        RUNNING, FINISHING, STOPPING -> 0
        QUEUED -> 1
        FAILED -> 2
        COMPLETE -> 3
        CANCELLED -> 4
    }
}

val urgentFirst = compareBy<Transfer> { it.phase.attention }.thenByDescending { it.id }

data class Transfer(
    val id: Long, val url: String, val options: Options,
    val created: Long = System.currentTimeMillis(), val phase: Phase = Phase.QUEUED,
    val reason: String = "", val count: Int = 0, val cover: String = "",
    val bytes: Long = 0, val total: Long = 0, val skipped: Int = 0,
    val sampleAt: Long = 0, val samples: List<Long> = emptyList()
) {
    private val source = URI(url)
    val host = source.host.lowercase().removePrefix("www.")
    val folders = if (options.bySite) listOf(host.take(100)) else emptyList()
    val directory = "Download/Cove/" + folders.joinToString("/").takeIf(String::isNotEmpty)?.plus("/").orEmpty()
    val archiveScope = buildString {
        append(options.destination.ifBlank { directory })
        if (options.destination.isNotBlank() && folders.isNotEmpty()) append("/" + folders.joinToString("/"))
        if (options.archiveMode) append("#archive")
        if (options.folderPattern.isNotBlank() || options.pattern.isNotBlank())
            append(JSONArray(listOf(options.folderPattern, options.pattern)))
    }
    val fileCount get() = if (count == 1) "1 file" else "$count files"
    val fraction get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null
    val status get() = if (phase == Phase.RUNNING && options.isRecording) "Recording" else phase.title
}

data class SavedFile(val uri: String, val name: String, val type: String)
data class Bookmark(val id: Long, val url: String, val label: String, val options: Options)

const val BATCH_LIMIT = 200
const val BATCH_TEXT_LIMIT = 256 * 1024
private val linkPattern = Regex("""(?i)https?://[^\s<>"']+""")

fun extractLinks(text: String): Sequence<String> = linkPattern.findAll(text).mapNotNull { parseLink(it.value) }
fun extractLink(text: String): String? = extractLinks(text).firstOrNull()

private fun parseLink(match: String): String? {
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

private class HistoryDb(context: Context) : SQLiteOpenHelper(context, "downloads.db", null, 6) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE transfers(
            id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT, created INTEGER, media TEXT,
            maximum INTEGER, bySite INTEGER, phase TEXT, reason TEXT DEFAULT '',
            backend TEXT NOT NULL DEFAULT 'GALLERY',
            settings TEXT, unmetered INTEGER NOT NULL DEFAULT 0, skipped INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE files(id INTEGER PRIMARY KEY,
            task INTEGER REFERENCES transfers(id) ON DELETE CASCADE, uri TEXT, name TEXT, type TEXT)""")
        db.execSQL("CREATE INDEX files_by_task ON files(task)")
        createLibraryTables(db)
        createTransferItems(db)
        createCatalog(db)
        db.createCheckHistory()
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE transfers ADD COLUMN backend TEXT NOT NULL DEFAULT 'GALLERY'")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE transfers ADD COLUMN settings TEXT")
            db.execSQL("ALTER TABLE transfers ADD COLUMN unmetered INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE transfers ADD COLUMN skipped INTEGER NOT NULL DEFAULT 0")
            createLibraryTables(db)
        }
        if (oldVersion < 4) createTransferItems(db)
        if (oldVersion < 5) {
            createCatalog(db)
            db.execSQL("""INSERT INTO library(uri,name,type,source,created,settings)
                SELECT f.uri, f.name, f.type, t.url, t.created, COALESCE(t.settings,'{}')
                FROM files f JOIN transfers t ON t.id=f.task""")
        }
        if (oldVersion < 6) db.createCheckHistory()
    }

    private fun createCatalog(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE library(id INTEGER PRIMARY KEY AUTOINCREMENT,
            uri TEXT, name TEXT, type TEXT, source TEXT, created INTEGER, settings TEXT,
            size INTEGER DEFAULT 0, sha TEXT DEFAULT '', metadata TEXT DEFAULT '{}',
            health TEXT DEFAULT 'Unchecked', checked INTEGER DEFAULT 0)""")
        db.execSQL("CREATE INDEX library_digest ON library(sha)")
    }

    private fun createTransferItems(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE transfer_items(
            task INTEGER NOT NULL REFERENCES transfers(id) ON DELETE CASCADE,
            item TEXT NOT NULL, PRIMARY KEY(task, item))""")
    }

    private fun createLibraryTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE archive(
            destination TEXT NOT NULL, item TEXT NOT NULL, PRIMARY KEY(destination,item))""")
        db.execSQL("""CREATE TABLE bookmarks(
            id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT NOT NULL, label TEXT NOT NULL,
            settings TEXT NOT NULL, UNIQUE(url, settings))""")
    }
}

/** Only durable transitions and completed files go to SQLite. Byte progress stays in memory. */
class Downloads(context: Context) : AutoCloseable {
    private val db = HistoryDb(context).writableDatabase
    val library = Library(context, db)
    private val partials = File(context.noBackupFilesDir, "cove-partials").also { destination ->
        val previous = File(context.cacheDir, "cove-partials")
        if (previous.exists() && !destination.exists()) previous.renameTo(destination)
    }
    private val rows = MutableStateFlow<List<Transfer>>(emptyList())
    val items = rows.asStateFlow()
    private val savedLinks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks = savedLinks.asStateFlow()

    init {
        db.execSQL("""UPDATE transfers SET phase='CANCELLED', reason='This download engine is no longer available.'
            WHERE backend NOT IN (${Backend.entries.joinToString { "'${it.name}'" }})
            AND phase IN ('QUEUED','RUNNING','FINISHING','STOPPING')""")
        db.execSQL("""UPDATE transfers SET phase='FAILED', reason='Recording interrupted. Retry to recover saved media.'
            WHERE phase='FINISHING' OR (phase='RUNNING' AND settings LIKE '%"recording":true%')""")
        db.execSQL("""UPDATE transfers SET phase='FAILED', reason='Interrupted. Retry to continue.'
            WHERE unmetered=0 AND phase IN ('RUNNING','QUEUED')""")
        db.execSQL("UPDATE transfers SET phase='QUEUED' WHERE unmetered=1 AND phase='RUNNING'")
        db.execSQL("UPDATE transfers SET phase='CANCELLED' WHERE phase='STOPPING'")
        rows.value = db.rawQuery("""SELECT t.id, url, created, media, maximum, bySite, phase, reason,
            (SELECT count(*) FROM files WHERE task=t.id),
            (SELECT uri FROM files WHERE task=t.id ORDER BY id LIMIT 1), backend, settings, skipped
            FROM transfers t ORDER BY t.id DESC""", null).use { c ->
            buildList {
                while (c.moveToNext()) add(Transfer(
                    c.getLong(0), c.getString(1),
                    c.getString(11)?.let(Options::read) ?: Options.read(JSONObject()
                        .put("media", c.getString(3)).put("limit", c.getInt(4))
                        .put("bySite", c.getInt(5) != 0).put("backend", c.getString(10)).toString()),
                    c.getLong(2), Phase.valueOf(c.getString(6)), c.getString(7),
                    c.getInt(8), c.getString(9).orEmpty(), skipped = c.getInt(12)
                ))
            }
        }
        refreshBookmarks()
        val retained = rows.value.filter { it.phase != Phase.COMPLETE && !it.options.retired }.mapTo(hashSetOf()) { it.id.toString() }
        partials.listFiles()?.filter { it.name !in retained }?.forEach { it.deleteRecursively() }
    }

    fun partialDirectory(id: Long) = File(partials, id.toString())

    fun add(url: String, options: Options): Transfer = addBatch(listOf(url), options).single()

    @Synchronized fun addBatch(urls: List<String>, options: Options): List<Transfer> {
        require(!options.retired)
        val entries = transaction { urls.map { insert(it, options) } }
        rows.value = entries.asReversed() + rows.value
        return entries
    }

    private fun insert(url: String, options: Options): Transfer {
        val now = System.currentTimeMillis()
        val id = db.insertOrThrow("transfers", null, ContentValues().apply {
            put("url", url)
            put("created", now)
            put("media", options.media.name)
            put("maximum", options.limit)
            put("bySite", options.bySite)
            put("backend", options.backendKey)
            put("settings", options.json().toString())
            put("unmetered", if (options.unmetered) 1 else 0)
            put("phase", Phase.QUEUED.name)
        })
        return Transfer(id, url, options, now)
    }

    fun find(id: Long) = rows.value.firstOrNull { it.id == id }

    override fun close() = db.close()

    private fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        return try {
            block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    private fun replace(entry: Transfer) {
        rows.value = rows.value.map { if (it.id == entry.id) entry else it }
    }

    @Synchronized fun transition(id: Long, phase: Phase, reason: String = "") {
        val item = find(id) ?: return
        if (!item.phase.active) return
        db.update("transfers", ContentValues().apply {
            put("phase", phase.name)
            put("reason", reason)
            put("skipped", item.skipped)
        }, "id=?", arrayOf(id.toString()))
        replace(item.copy(phase = phase, reason = reason, bytes = 0, total = 0))
    }

    @Synchronized fun next(unmetered: Boolean, schedule: Int = 0): Transfer? {
        val item = rows.value.lastOrNull { it.phase == Phase.QUEUED && it.options.unmetered == unmetered && it.options.scheduled == schedule }
            ?: return null
        transition(item.id, Phase.RUNNING)
        return item
    }

    @Synchronized fun retry(ids: Set<Long>?, manual: Boolean = false): List<Transfer> {
        val pending = rows.value.filter {
            if (!it.options.canRetry) return@filter false
            if (ids == null) it.phase == Phase.FAILED
            else it.id in ids && (it.phase == Phase.FAILED || it.phase == Phase.CANCELLED)
        }
        if (pending.isEmpty()) return pending
        val retried = transaction {
            pending.map { previous ->
                val item = if (manual) previous.copy(options = previous.options.copy(scheduled = 0)) else previous
                db.update("transfers", ContentValues().apply {
                    put("phase", Phase.QUEUED.name)
                    put("settings", item.options.json().toString())
                    put("reason", "")
                    put("skipped", 0)
                }, "id=?", arrayOf(item.id.toString()))
                item.copy(phase = Phase.QUEUED, reason = "", bytes = 0, total = 0, skipped = 0)
            }
        }
        val replacements = retried.associateBy { it.id }
        rows.value = rows.value.map { replacements[it.id] ?: it }
        return retried
    }

    @Synchronized fun cancel(id: Long) {
        when (find(id)?.phase) {
            Phase.QUEUED -> transition(id, Phase.CANCELLED)
            Phase.RUNNING, Phase.FINISHING -> transition(id, Phase.STOPPING)
            else -> Unit
        }
    }

    @Synchronized fun finishRecording(id: Long) {
        val item = find(id) ?: return
        if (item.phase == Phase.RUNNING && item.options.isRecording) transition(id, Phase.FINISHING)
    }

    @Synchronized fun progress(id: Long, bytes: Long, total: Long) {
        val item = find(id) ?: return
        if (item.phase != Phase.RUNNING) return
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = now - item.sampleAt
        val speed = if (item.sampleAt > 0 && elapsed > 0 && bytes >= item.bytes)
            ((bytes - item.bytes) * 1000 / elapsed) else 0
        replace(item.copy(bytes = bytes, total = total, sampleAt = now,
            samples = if (bytes == 0L || bytes < item.bytes) emptyList() else (item.samples + speed).takeLast(40)))
    }

    @Synchronized fun skip(id: Long, key: String): Boolean {
        val item = find(id) ?: return false
        if (db.rawQuery("SELECT 1 FROM transfer_items WHERE task=? AND item=?",
                arrayOf(id.toString(), key)).use { it.moveToFirst() }) return true
        if (!item.options.skipExisting) return false
        val found = db.rawQuery("SELECT 1 FROM archive WHERE destination=? AND item=?",
            arrayOf(item.archiveScope, key)).use { it.moveToFirst() }
        if (found) replace(item.copy(skipped = item.skipped + 1))
        return found
    }

    fun remainingLimit(item: Transfer): Int {
        if (item.options.limit == 0) return 0
        if (item.options.cbz) return item.options.limit
        val saved = db.rawQuery("SELECT COUNT(*) FROM transfer_items WHERE task=?",
            arrayOf(item.id.toString())).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
        return if (saved < item.options.limit) item.options.limit - saved else -1
    }

    fun saved(id: Long, file: SavedFile) = saved(id, listOf(file), "")

    @Synchronized fun saved(id: Long, files: List<SavedFile>, key: String, records: List<LibraryEntry>? = null) {
        val item = checkNotNull(find(id))
        transaction {
            (records ?: files.map { LibraryEntry.from(it, item) }).forEach(library::insert)
            files.forEach { file ->
                db.insertOrThrow("files", null, ContentValues().apply {
                    put("task", id)
                    put("uri", file.uri)
                    put("name", file.name)
                    put("type", file.type)
                })
            }
            if (key.isNotEmpty()) {
                db.insertWithOnConflict("transfer_items", null, ContentValues().apply {
                    put("task", id)
                    put("item", key)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                db.insertWithOnConflict("archive", null, ContentValues().apply {
                    put("destination", item.archiveScope)
                    put("item", key)
                }, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
        library.refresh(onlyNew = true)
        replace(item.copy(count = item.count + files.size, cover = item.cover.ifEmpty { files.first().uri },
            bytes = 0, total = 0))
    }

    @Synchronized fun restoreHistory(history: List<Transfer>) {
        val known = rows.value.mapTo(mutableSetOf()) { it.url to it.created }
        val imported = transaction {
            history.filter { known.add(it.url to it.created) }.map { row ->
                val id = insert(row.url, row.options).id
                val reason = "Restored history. Find restored media in Library."
                db.update("transfers", ContentValues().apply {
                    put("created", row.created); put("phase", row.phase.name); put("reason", reason)
                }, "id=?", arrayOf(id.toString()))
                row.copy(id = id, reason = reason)
            }
        }
        rows.value = (rows.value + imported).sortedByDescending { it.created }
    }

    @Synchronized fun bookmark(url: String, label: String, options: Options) {
        db.insertWithOnConflict("bookmarks", null, ContentValues().apply {
            put("url", url)
            put("label", label)
            put("settings", options.json().toString())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        refreshBookmarks()
    }

    @Synchronized fun removeBookmark(id: Long) {
        db.delete("bookmarks", "id=?", arrayOf(id.toString()))
        refreshBookmarks()
    }

    private fun refreshBookmarks() {
        savedLinks.value = db.rawQuery("SELECT id,url,label,settings FROM bookmarks ORDER BY id DESC", null)
            .use { cursor -> buildList {
                while (cursor.moveToNext()) {
                    val options = Options.read(cursor.getString(3))
                    if (!options.retired) add(Bookmark(cursor.getLong(0), cursor.getString(1), cursor.getString(2), options))
                }
            } }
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
        partialDirectory(id).deleteRecursively()
        rows.value = rows.value.filterNot { it.id == id }
    }

    @Synchronized fun clearFinished(cancelledOnly: Boolean = false) {
        val phases = if (cancelledOnly) listOf(Phase.CANCELLED) else Phase.entries.filterNot { it.active }
        val removed = rows.value.filter { it.phase in phases }
        val placeholders = phases.joinToString(",") { "?" }
        db.delete("transfers", "phase IN ($placeholders)", phases.map { it.name }.toTypedArray())
        removed.forEach { partialDirectory(it.id).deleteRecursively() }
        rows.value = rows.value.filterNot { it.phase in phases }
    }
}
