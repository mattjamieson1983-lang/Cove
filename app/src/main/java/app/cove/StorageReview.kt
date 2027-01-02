package app.cove

import android.util.Xml
import org.xmlpull.v1.XmlPullParser

internal data class StoredMediaInfo(val archiveBytes: Long, val mediaBytes: Long, val checksum: String)
internal enum class StorageFinding(val title: String) {
    MISSING("Missing media ZIP"), SIZE("Unexpected ZIP size"), EXTRA("No visible reference"),
    COPY("Separate copy in use")
}
internal data class StorageItem(val name: String, val bytes: Long?, val kind: StorageFinding)
internal data class StorageReview(
    val snapshots: Int, val batches: Int, val references: Long, val objects: Int,
    val knownBytes: Long, val unknownSizes: Int, val issues: List<StorageItem>
) {
    val broken = issues.count { it.kind == StorageFinding.MISSING || it.kind == StorageFinding.SIZE }
    val additional = issues.count { it.kind == StorageFinding.EXTRA }
    val copies = issues.count { it.kind == StorageFinding.COPY }
}

internal fun storageReview(files: Map<String,Long>, expected: Map<String,StoredMediaInfo>,
    refs: Long, snapshots: Int, batches: Int): StorageReview {
    val issues = mutableListOf<StorageItem>()
    val seen = mutableSetOf<Pair<String,Long>>()
    for ((name, info) in expected.toSortedMap()) {
        val actual = files[name]
        val kind = when {
            actual == null -> StorageFinding.MISSING
            actual >= 0 && actual != info.archiveBytes -> StorageFinding.SIZE
            !seen.add(info.checksum to info.mediaBytes) -> StorageFinding.COPY
            else -> continue
        }
        issues.add(StorageItem(name,actual?.takeIf { it >= 0 },kind))
    }
    var known = 0L
    var unknown = 0
    for ((name, bytes) in files) {
        if (bytes < 0) unknown++ else known = Math.addExact(known,bytes)
        if (name !in expected) issues.add(StorageItem(name,bytes.takeIf { it >= 0 },StorageFinding.EXTRA))
    }
    return StorageReview(snapshots,batches,refs,files.size,known,unknown,
        issues.sortedWith(compareBy({ it.kind.ordinal },{ it.name })))
}

internal fun isStorageRecord(name: String): Boolean {
    if (snapshotName.matches(name) || syncBatchName.matches(name) || blobName.matches(name)) return true
    // A verification export can legitimately sit alongside its original snapshot.
    if (name.endsWith("-verification.csv") && snapshotName.matches(name.removeSuffix("-verification.csv") + ".zip"))
        return false
    if (listOf("cove-snapshot-", "cove-sync-", "cove-media-").any { name.startsWith(it,true) })
        throw BackupIssue("A backup record has an unexpected name. Check for renamed or incomplete files.")
    return false
}

/** Never follow a returned href. All requests resolve the validated name in the configured folder. */
internal fun parseStorageListing(xml: String): Map<String, Long> {
    require(!xml.contains("<!DOCTYPE",true))
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
    parser.setInput(xml.reader())
    val result = mutableMapOf<String,Long>()
    var root = false
    var inResponse = false
    var inProperties = false
    var href: String? = null
    var size: Long? = null
    var failed = false
    var statusSeen = false
    var propertyStatus = false
    fun incomplete(): Nothing =
        throw BackupIssue("WebDAV returned an incomplete or duplicate record. Check the folder and try again.")
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.eventType != XmlPullParser.START_TAG && parser.eventType != XmlPullParser.END_TAG) continue
        val tag = parser.name
        val depth = parser.depth
        if (depth == 1 && (tag != "multistatus" || parser.namespace != "DAV:")) incomplete()
        if (parser.namespace != "DAV:") continue
        if (parser.eventType == XmlPullParser.START_TAG) {
            when {
                depth == 1 -> {
                    if (root) incomplete()
                    root = true
                }
                tag == "response" -> {
                    if (inResponse || depth != 2) incomplete()
                    inResponse = true
                    href = null
                    size = null
                    failed = false
                    statusSeen = false
                }
                tag == "href" && depth <= 3 -> {
                    if (!inResponse || depth != 3 || href != null) incomplete()
                    href = parser.nextText().trim().ifEmpty { incomplete() }
                }
                tag == "propstat" -> {
                    if (!inResponse || inProperties || depth != 3) incomplete()
                    inProperties = true
                    propertyStatus = false
                }
                inProperties && tag == "getcontentlength" && depth == 5 -> {
                    val bytes = parser.nextText().trim()
                    if (bytes.isNotEmpty()) {
                        val parsed = bytes.toLongOrNull() ?: incomplete()
                        if (parsed < 0 || (size != null && size != parsed)) incomplete()
                        size = parsed
                    }
                }
                tag == "status" && depth <= 4 -> {
                    if (!inResponse || depth != (if (inProperties) 4 else 3)) incomplete()
                    val code = parser.nextText().trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: incomplete()
                    if (!inProperties && code !in 200..299) incomplete()
                    if (code !in 200..299) failed = true
                    if (inProperties) propertyStatus = true
                    statusSeen = true
                }
                tag == "error" && depth <= 3 -> incomplete()
            }
        } else if (tag == "propstat") {
            if (!propertyStatus) incomplete()
            inProperties = false
        } else if (tag == "response") {
            if (!inResponse || !statusSeen) incomplete()
            inResponse = false
            val path = href ?: incomplete()
            val name = android.net.Uri.decode(path.substringAfterLast('/'))
            if (isStorageRecord(name) && (failed || result.put(name,size ?: -1) != null)) incomplete()
        }
    }
    if (!root || inResponse) incomplete()
    return result
}
