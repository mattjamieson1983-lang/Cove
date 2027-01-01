package app.cove

import android.util.JsonWriter
import java.io.OutputStream
import java.io.InterruptedIOException
import java.time.Instant

internal enum class ReportFormat(val label: String, val mime: String, val extension: String) {
    CSV("CSV", "text/csv", "csv"), JSON("JSON", "application/json", "json")
}

private val csvControlCharacters = Regex("""[\p{Cc}]+""")

/** CSV quote escaping alone doesn't prevent a spreadsheet from interpreting a file name as a formula. */
internal fun csvValue(raw: String): String {
    val value = raw.replace(csvControlCharacters, " ")
    val start = value.dropWhile { it.isWhitespace() || it == '\uFEFF' }.firstOrNull()
    val safe = if (start != null && start in "=+-@＝＋－＠") "'$value" else value
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

internal fun writeLibraryReport(output: OutputStream, rows: List<LibraryEntry>, format: ReportFormat,
    includeDetails: Boolean, active: () -> Boolean = { true }) {
    val fields = listOf("id", "name", "type", "sizeBytes", "sha256", "health", "checkedUTC", "addedUTC")
    val details = listOf("creator", "collection", "tags", "sourceHost")
    val names = if (includeDetails) fields + details else fields
    fun date(time: Long) = if (time > 0) Instant.ofEpochMilli(time).toString() else ""
    fun record(e: LibraryEntry): List<Any> {
        if (!active()) throw InterruptedIOException()
        val base = listOf(e.id, e.name, e.type, e.size, e.sha256, e.health, date(e.checked), date(e.created))
        return if (!includeDetails) base else base + listOf(e.creator, e.collection, e.tags, e.host)
    }
    val out = output.bufferedWriter(Charsets.UTF_8)
    when (format) {
        ReportFormat.CSV -> {
            out.write(names.joinToString(",") + "\r\n")
            for (e in rows) {
                out.write(record(e).joinToString(",") { if (it is Number) it.toString() else csvValue(it.toString()) })
                out.write("\r\n")
            }
        }
        ReportFormat.JSON -> {
            val json = JsonWriter(out)
            json.beginObject().name("schema").value(1L).name("items").beginArray()
            for (e in rows) {
                json.beginObject()
                record(e).forEachIndexed { i, field ->
                    json.name(names[i])
                    if (field is Number) json.value(field) else json.value(field.toString())
                }
                json.endObject()
            }
            json.endArray().endObject()
        }
    }
    out.flush()
}
