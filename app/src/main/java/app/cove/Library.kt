package app.cove

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal fun safeSource(url: String) = extractLink(url)?.substringBefore('#')?.substringBefore('?').orEmpty()
internal fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toString()
internal fun String.cleanPart(limit: Int = 100): String {
    val trimmed = replace(Regex("""[\p{Cc}<>:"/\\|?*]+"""), "_").trim(' ', '.')
    return trimmed.take(limit).encodeToByteArray().take(160).toByteArray().decodeToString()
        .trimEnd('\uFFFD', '.', ' ').ifBlank { "Untitled" }
}

internal fun Transfer.expand(template: String, base: String, meta: JSONObject): String {
    val fields = mapOf("name" to base, "id" to id.toString(), "date" to day(created), "site" to host,
        "creator" to meta.optString("creator").ifBlank { host },
        "title" to meta.optString("title").ifBlank { base })
    return Regex("""\{([a-z]+)}""").replace(template) { fields[it.groupValues[1]] ?: it.value }.cleanPart()
}

internal fun fingerprint(input: InputStream, cancelled: () -> Boolean = { false }): Pair<String, Long> {
    val hash = MessageDigest.getInstance("SHA-256")
    var count = 0L
    val chunk = ByteArray(128 * 1024)
    while (true) {
        check(!cancelled())
        val length = input.read(chunk)
        if (length < 0) break
        hash.update(chunk, 0, length)
        count += length
    }
    val alphabet = "0123456789abcdef"
    val digest = buildString {
        for (byte in hash.digest()) {
            append(alphabet[byte.toInt().ushr(4) and 15])
            append(alphabet[byte.toInt() and 15])
        }
    }
    return digest to count
}

private fun differenceHash(image: Bitmap): Long {
    val scaled = image.scale(9, 8, filter = true)
    var hash = 0L
    for (row in 0..7) for (col in 0..7) {
        if (scaled.getColor(col, row).luminance() > scaled.getColor(col + 1, row).luminance())
            hash = hash or (1L shl (row * 8 + col))
    }
    if (scaled != image) scaled.recycle()
    return hash
}

internal fun analyze(file: File, type: String, meta: JSONObject) {
    runCatching {
        if (type.startsWith("image/")) {
            runCatching {
                val exif = ExifInterface(file)
                val camera = listOfNotNull(exif.getAttribute(ExifInterface.TAG_MAKE),
                    exif.getAttribute(ExifInterface.TAG_MODEL)).distinct().joinToString(" ")
                meta.put("camera", camera.take(100))
                meta.put("taken", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.take(50))
                meta.put("orientation", exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return
            meta.put("width", opts.outWidth).put("height", opts.outHeight)
            opts.inJustDecodeBounds = false
            while (maxOf(opts.outHeight, opts.outWidth) / opts.inSampleSize.coerceAtLeast(1) > 128)
                opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
            BitmapFactory.decodeFile(file.path, opts)?.let {
                meta.put("imageHash", differenceHash(it).toString())
                it.recycle()
            }
        } else if (type.startsWith("video/") || type.startsWith("audio/")) {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.absolutePath)
                run {
                    fun field(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0L
                    meta.put("durationMs", field(MediaMetadataRetriever.METADATA_KEY_DURATION))
                        .put("width", field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                        .put("height", field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                        .put("bitrate", field(MediaMetadataRetriever.METADATA_KEY_BITRATE))
                }
            } finally { reader.release() }
        }
    }
}

data class LibraryEntry(
    val id: Long, val uri: String, val name: String, val type: String, val size: Long, val sha256: String,
    val source: String, val created: Long, val settings: String, val metadata: String,
    val health: String = "Unchecked", val checked: Long = 0
) {
    private val info by lazy { JSONObject(metadata) }
    val creator get() = info.optString("creator")
    val title get() = info.optString("title").ifBlank { name }
    val tags get() = info.optString("tags")
    val collection get() = info.optString("collection")
    val favorite get() = info.optBoolean("favorite")
    val imageHash get() = info.optString("imageHash").toLongOrNull()
    val host get() = source.toUri().host.orEmpty()
    val date get() = day(created)
    val damaged get() = health == "Changed" || health == "Missing" || health == "Unavailable"
    fun json() = JSONObject(metadata).put("name", name).put("type", type)
        .put("size", size).put("sha256", sha256).put("source", safeSource(source)).put("created", created)
    val recording by lazy { JSONObject(settings).optBoolean("recording") }
    private val searchable by lazy {
        "$name $title $creator $collection $tags $host $type $date $sha256".lowercase(Locale.ROOT)
    }
    fun matches(query: String) = query.lowercase(Locale.ROOT).split(' ').all { it in searchable }
    companion object {
        fun from(file: SavedFile, item: Transfer) = LibraryEntry(0, file.uri, file.name, file.type, 0, "",
            item.url, item.created, item.options.json().toString(), "{}")
    }
}

/** The catalog survives clearing download history. Only Android-granted URIs are opened. */
class Library(private val context: Context, private val db: SQLiteDatabase) {
    private val rows = MutableStateFlow<List<LibraryEntry>>(emptyList())
    val entries = rows.asStateFlow()
    init { refresh() }

    internal fun checkHistory(id: Long) = db.checkHistory(id)

    internal fun insert(e: LibraryEntry) {
        val id = db.insertOrThrow("library", null, ContentValues().apply {
            put("uri", e.uri); put("name", e.name); put("type", e.type)
            put("source", e.source); put("created", e.created); put("settings", e.settings)
            put("size", e.size); put("sha", e.sha256); put("metadata", e.metadata)
            put("health", e.health); put("checked", e.checked)
        })
        if (e.checked > 0) db.recordCheck(id, e.health, e.checked)
    }

    @Synchronized internal fun refresh(onlyNew: Boolean = false) {
        val previous = if (onlyNew) rows.value else emptyList()
        val latest = previous.firstOrNull()?.id ?: 0L
        rows.value = readEntries(latest) + previous
    }

    private fun readEntries(latest: Long) =
        db.rawQuery("""SELECT id,uri,name,type,size,sha,source,created,settings,metadata,health,checked
            FROM library WHERE id > ? ORDER BY id DESC""", arrayOf(latest.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(LibraryEntry(c.getLong(0), c.getString(1), c.getString(2),
                    c.getString(3), c.getLong(4), c.getString(5), c.getString(6), c.getLong(7),
                    c.getString(8), c.getString(9), c.getString(10), c.getLong(11)))
            }
        }

    private fun transaction(block: () -> Unit) {
        db.beginTransaction()
        try { block(); db.setTransactionSuccessful() } finally { db.endTransaction() }
        refresh()
    }

    internal fun importLinked(items: List<LibraryEntry>) = transaction {
        items.forEach { insert(it) }
    }

    internal fun applyFolderReview(review: FolderReview, addNew: Boolean) = transaction {
        // Check in the transaction, even if a background writer hasn't refreshed the UI yet.
        if (readEntries(0) != review.before)
            throw BackupIssue("Your library changed during review. Scan the folder again.")
        for ((file, originals) in review.matches) {
            require(file.uri.toUri().scheme == "content" && file.sha256.matches(Regex("[0-9a-f]{64}")))
            for (original in originals) {
                require(original.sha256 == file.sha256 && original.size == file.size)
                val now = System.currentTimeMillis()
                val updated = db.update("library", ContentValues().apply {
                    put("uri",file.uri)
                    put("checked",now)
                    put("health","Verified")
                }, "id=? AND uri=? AND sha=? AND size=? AND health IN ('Missing','Unavailable')",
                    arrayOf(original.id.toString(), original.uri, original.sha256, original.size.toString()))
                if (updated != 1) throw BackupIssue("A library entry changed. Scan again.")
                db.recordCheck(original.id, "Reconnected", now)
            }
        }
        if (addNew) review.additions.forEach { file ->
            require(file.uri.toUri().scheme == "content" && file.sha256.matches(Regex("[0-9a-f]{64}")))
            insert(file)
        }
    }

    fun removeEntries(ids: Set<Long>) = transaction {
        for (id in ids) db.delete("library","id=?",arrayOf(id.toString()))
    }

    internal fun repairBatch(items: List<RestoredMedia>, targets: Map<String, List<LibraryEntry>>): Int {
        var count = 0
        transaction {
            for (item in items) {
                require(item.file.uri.toUri().scheme == "content")
                for (entry in targets.getValue(item.sha256)) {
                    require(entry.size == item.size && entry.sha256 == item.sha256 && entry.sha256.isNotEmpty())
                    val now = System.currentTimeMillis()
                    val updated = db.update("library", ContentValues().apply {
                        put("uri", item.file.uri)
                        put("health", "Verified")
                        put("checked", now)
                    }, "id=? AND uri=? AND sha=? AND health IN ('Changed','Missing')",
                        arrayOf(entry.id.toString(), entry.uri, item.sha256))
                    check(updated == 1) { "The item changed during repair." }
                    db.recordCheck(entry.id, "Repaired", now)
                    count++
                }
            }
        }
        return count
    }

    internal fun restoreBatch(items: List<RestoredMedia>) = transaction {
        for (item in items) {
            val incoming = item.metadata
            val meta = JSONObject()
            for (key in listOf("title","creator","description","tags","collection","imageHash","engine","published","codec","camera","taken"))
                meta.put(key, incoming.optString(key).take(if (key == "description") 12000 else 500))
            meta.put("favorite", incoming.optBoolean("favorite"))
            for (key in listOf("width","height","durationMs","bitrate","orientation"))
                meta.put(key, incoming.optLong(key).coerceAtLeast(0))
            val now = System.currentTimeMillis()
            require(item.file.uri.toUri().scheme == "content" && item.sha256.matches(Regex("[0-9a-f]{64}")))
            insert(LibraryEntry(0, item.file.uri, item.file.name, item.file.type, item.size, item.sha256,
                safeSource(incoming.optString("source")), incoming.optLong("created", now).coerceIn(0, now),
                "{}", meta.toString(), "Verified", now))
        }
    }

    fun edit(ids: Set<Long>, favorite: Boolean? = null, collection: String? = null, tags: String? = null) =
        transaction {
            entries.value.filter { it.id in ids }.forEach { e ->
                val meta = JSONObject(e.metadata)
                favorite?.let { meta.put("favorite", it) }
                collection?.let { meta.put("collection", it.take(100).trim()) }
                tags?.let { meta.put("tags", it.take(500).trim()) }
                db.update("library", ContentValues().apply { put("metadata", meta.toString()) },
                    "id=?", arrayOf(e.id.toString()))
            }
        }

    fun verify(items: List<LibraryEntry>, cancelled: () -> Boolean = { false }, progress: (Int) -> Unit = {}) {
        try {
            for ((i,e) in items.withIndex()) {
                if (cancelled()) break
                val values = ContentValues()
                var observed: Pair<String, Long>? = null
                val state = try {
                    val uri = e.uri.toUri()
                    require(uri.scheme == "content")
                    val measurement = checkNotNull(context.contentResolver.openInputStream(uri)).use { fingerprint(it, cancelled) }
                    observed = measurement
                    val (digest, length) = measurement
                    if (e.sha256.isBlank()) {
                        values.put("sha", digest)
                        values.put("size", length)
                        "Verified"
                    } else if (digest == e.sha256 && e.size == length) "Verified" else "Changed"
                } catch (_: java.io.FileNotFoundException) { "Missing" }
                catch (_: Exception) { "Unavailable" }
                if (cancelled()) break
                val now = System.currentTimeMillis()
                values.put("health", state)
                values.put("checked", now)
                db.beginTransaction()
                try {
                    val updated = db.update("library", values, "id=? AND uri=? AND sha=? AND checked=?",
                        arrayOf(e.id.toString(), e.uri, e.sha256, e.checked.toString()))
                    if (updated == 1) {
                        db.recordCheck(e.id, if (state == "Verified" && e.sha256.isBlank()) "Baseline" else state,
                            now, observed)
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                progress(i+1)
            }
        } finally { refresh() }
    }

    fun duplicate(sha: String, destination: String, cancelled: () -> Boolean): LibraryEntry? =
        entries.value.firstOrNull { e ->
            e.sha256 == sha && e.source.isNotEmpty() && !e.damaged && JSONObject(e.settings).optString("destination") == destination &&
                runCatching {
                    context.contentResolver.openInputStream(e.uri.toUri())?.use { fingerprint(it, cancelled).first } == sha
                }.getOrDefault(false)
        }
}

internal fun List<LibraryEntry>.storageBytes() = distinctBy { it.uri }.sumOf { it.size }
