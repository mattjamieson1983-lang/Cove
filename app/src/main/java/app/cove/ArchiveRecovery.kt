package app.cove

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.URI
import org.json.JSONObject

internal data class VerifiedArchiveFile(val file: FolderFile, val sha: String, val size: Long)
internal class VerifiedArchive(val manifest: FolderFile, val files: Map<String,VerifiedArchiveFile>)
private const val MAX_METADATA = 4 * 1024 * 1024

private fun invalidArchive(): Nothing =
    throw BackupIssue("The archive metadata doesn’t match the verified files. Use Scan a folder to link files without metadata.")

/** Only an explicit user action can open a source. Drop credentials, queries and fragments. */
internal fun archiveSource(raw: String): String = runCatching {
    if (raw.length > 4096 || raw.any { it.isISOControl() }) return ""
    val link = URI(raw.substringBefore('#').substringBefore('?'))
    if (link.scheme?.lowercase() !in setOf("http","https") || link.rawUserInfo != null ||
        link.host.isNullOrEmpty() || link.port !in -1..65535) return ""
    link.toASCIIString()
}.getOrDefault("")

private fun Context.readArchiveMetadata(archive: VerifiedArchive, active: () -> Boolean): String {
    val record = archive.files.getValue("metadata.json")
    if (record.size > MAX_METADATA) throw BackupIssue("Archive metadata exceeds the 4 MiB recovery limit.")
    val bytes = ByteArrayOutputStream()
    openBackup(record.file.uri).use { input ->
        val chunk = ByteArray(16384)
        while (true) {
            if (!active()) throw InterruptedIOException()
            val count = input.read(chunk)
            if (count < 0) break
            if (bytes.size() + count > record.size) invalidArchive()
            bytes.write(chunk,0,count)
        }
    }
    val data = bytes.toByteArray()
    if (data.size.toLong() != record.size || fingerprint(data.inputStream()).first != record.sha) invalidArchive()
    return data.decodeToString(throwOnInvalidSequence = true)
}

private val textLimits = mapOf("title" to 500, "creator" to 300, "collection" to 100, "tags" to 500,
    "engine" to 100, "description" to 4096)
private val directories = setOf("media","subtitles","thumbnails")

/** Paths are lookup keys only. All document IDs, names and media types come from the Android picker. */
private fun JsonReader.archiveRow(archive: VerifiedArchive, seen: MutableSet<String>, now: Long): LibraryEntry? {
    val fields = mutableSetOf<String>()
    val info = JSONObject()
    var path = ""
    var name = ""
    var size = -1L
    var sha = ""
    var source = ""
    var created = now
    beginObject()
    while (hasNext()) {
        val key = nextName()
        if (!fields.add(key)) invalidArchive()
        when (key) {
            "path" -> path = nextString()
            "name" -> name = nextString()
            "size" -> size = nextLong()
            "sha256" -> sha = nextString()
            "source" -> if (peek() == JsonToken.STRING) source = archiveSource(nextString()) else skipValue()
            "created" -> created = nextLong().takeIf { it in 0L..253402300799999L } ?: now
            in textLimits -> if (peek() == JsonToken.STRING)
                info.put(key, nextString().take(textLimits.getValue(key)).filterNot { it.isISOControl() })
                else skipValue()
            else -> skipValue()
        }
    }
    endObject()
    val stored = archive.files[path] ?: invalidArchive()
    val file = stored.file
    if (path.substringBefore('/') !in directories || path.substringAfter('/') != name || file.name != name ||
        !seen.add(path) || sha.lowercase() != stored.sha || size != stored.size) invalidArchive()
    if (!isLibraryDocument(name,file.type)) return null
    if (info.optString("collection").isBlank()) info.put("collection","Linked archives")
    return LibraryEntry(0,file.uri.toString(),file.name,file.type,size,stored.sha,source,created,
        "{}",info.toString(),"Verified",now)
}

internal fun Context.reviewArchive(archive: VerifiedArchive, before: List<LibraryEntry>,
    active: () -> Boolean): FolderReview {
    val json = readArchiveMetadata(archive,active)
    val seen = mutableSetOf<String>()
    val knownUris = before.mapTo(hashSetOf()) { it.uri }
    val known = before.mapTo(hashSetOf()) { it.sha256 to it.size }
    val additions = mutableListOf<LibraryEntry>()
    val now = System.currentTimeMillis()
    var duplicates = 0
    var unsupported = 0
    var found = false
    try {
        JsonReader(json.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() != "files") { reader.skipValue(); continue }
                if (found) invalidArchive()
                found = true
                reader.beginArray()
                while (reader.hasNext()) {
                    if (!active()) throw InterruptedIOException()
                    val entry = reader.archiveRow(archive,seen,now)
                    when {
                        entry == null -> unsupported++
                        !knownUris.add(entry.uri) || !known.add(entry.sha256 to entry.size) -> duplicates++
                        else -> additions.add(entry)
                    }
                }
                reader.endArray()
            }
            reader.endObject()
            if (!found || seen.isEmpty() || reader.peek() != JsonToken.END_DOCUMENT) invalidArchive()
        }
    } catch (cancelled: InterruptedIOException) {
        throw cancelled
    } catch (_: Exception) {
        invalidArchive()
    }
    return FolderReview(before,emptyList(),additions,duplicates,unsupported)
}

internal fun Context.recheckArchiveIndex(archive: VerifiedArchive, active: () -> Boolean) {
    val expected = openBackup(archive.manifest.uri).use { readChecksums(it,active) }
    if (expected.size != archive.files.size || archive.files.any { (path, item) -> expected[path] != item.sha })
        throw BackupIssue("The checksum list changed. Verify the folder again.")
    readArchiveMetadata(archive,active)
}
