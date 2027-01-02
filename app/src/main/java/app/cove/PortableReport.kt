package app.cove

import android.util.JsonReader
import android.util.JsonToken
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException

internal data class ReportItem(val name: String, val size: Long, val sha: String)
internal data class ReportMatch(val item: ReportItem, val found: String?) {
    val status get() = when {
        item.sha.isEmpty() -> "No recorded checksum"
        found == null -> "No match found"
        found == item.name -> "Verified"
        else -> "Verified under a different name"
    }
}

internal class ReportCheck(val rows: List<ReportMatch>, val scanned: Int, val inaccessible: Int) {
    val issues = rows.filter { it.found == null }
    val matches = rows.size - issues.size
    val renamed = rows.count { it.found != null && it.found != it.item.name }
}

private fun invalidReport(): Nothing =
    throw BackupIssue("Choose a Cove JSON file report with up to 50,000 entries and 32 MiB of data.")

private val reportChecksum = Regex("[a-f0-9]{64}")
private val reportSize = Regex("0|[1-9][0-9]{0,18}")

/** Do not interpret paths, links or permissions from a report. Only read expected display names and content identities. */
internal fun parseFileReport(input: InputStream, active: () -> Boolean): List<ReportItem> {
    val limited = object : FilterInputStream(input) {
        var remaining = 32L * 1024 * 1024
        fun count(amount: Int) {
            if (!active()) throw InterruptedIOException()
            if (amount > 0) remaining -= amount
            if (remaining < 0) invalidReport()
        }
        override fun read(): Int = super.read().also { count(if (it < 0) 0 else 1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer,offset,length).also { count(it) }
    }
    val rows = mutableListOf<ReportItem>()
    fun JsonReader.string() = if (peek() == JsonToken.STRING) nextString() else invalidReport()
    fun JsonReader.number(): Long {
        if (peek() != JsonToken.NUMBER) invalidReport()
        return nextString().takeIf(reportSize::matches)?.toLongOrNull() ?: invalidReport()
    }
    fun JsonReader.record() {
        if (rows.size >= 50_000) invalidReport()
        if (!active()) throw InterruptedIOException()
        var name: String? = null
        var size: Long? = null
        var sha: String? = null
        beginObject()
        val fields = mutableSetOf<String>()
        while (hasNext()) {
            val field = nextName()
            if (fields.size >= 32 || !fields.add(field)) invalidReport()
            when (field) {
                "name" -> name = string().takeIf { it.isNotBlank() && it.length <= 1024 } ?: invalidReport()
                "sizeBytes" -> size = number()
                "sha256" -> sha = string().lowercase().takeIf { it.isEmpty() || reportChecksum.matches(it) } ?: invalidReport()
                else -> when (peek()) {
                    JsonToken.STRING, JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> skipValue()
                    else -> invalidReport()
                }
            }
        }
        endObject()
        rows += ReportItem(name ?: invalidReport(),size ?: invalidReport(),sha ?: invalidReport())
    }
    try {
        JsonReader(limited.reader(Charsets.UTF_8)).use { reader ->
            var schema = false
            var items = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "schema" -> {
                        if (schema || reader.number() != 1L) invalidReport()
                        schema = true
                    }
                    "items" -> {
                        if (items) invalidReport()
                        items = true
                        reader.beginArray()
                        while (reader.hasNext()) reader.record()
                        reader.endArray()
                    }
                    else -> invalidReport()
                }
            }
            reader.endObject()
            if (!schema || !items || rows.isEmpty() || reader.peek() != JsonToken.END_DOCUMENT) invalidReport()
        }
    } catch (cancelled: InterruptedIOException) {
        throw cancelled
    } catch (_: Exception) {
        invalidReport()
    }
    return rows
}

/** The selected directory is the sole source of candidate URIs. Read each document only once. */
internal fun compareReport(items: List<ReportItem>, files: Sequence<FolderFile>,
    active: () -> Boolean, progress: (Int) -> Unit, open: (FolderFile) -> InputStream): ReportCheck {
    fun checkActive() { if (!active()) throw InterruptedIOException() }
    val targets = items.filter { it.sha.isNotEmpty() }.groupBy { it.sha to it.size }
        .mapValues { (_, rows) -> rows.mapTo(hashSetOf()) { it.name } }
    val found = mutableMapOf<Pair<String,Long>,String>()
    val names = mutableSetOf<Pair<Pair<String,Long>,String>>()
    var scanned = 0
    var inaccessible = 0
    if (targets.isNotEmpty()) for (file in files) {
        checkActive()
        progress(++scanned)
        val identity = try {
            open(file).use { fingerprint(it) { !active() } }
        } catch (_: Exception) {
            checkActive()
            inaccessible++
            continue
        }
        if (identity in targets) {
            found.putIfAbsent(identity,file.name)
            if (file.name in targets.getValue(identity)) names.add(identity to file.name)
        }
    }
    checkActive()
    val rows = items.map {
        val identity = it.sha to it.size
        ReportMatch(it,if ((identity to it.name) in names) it.name else found[identity])
    }
    return ReportCheck(rows,scanned,inaccessible)
}
