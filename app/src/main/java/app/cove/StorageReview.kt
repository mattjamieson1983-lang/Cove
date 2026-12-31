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
    if (listOf("cove-snapshot-", "cove-sync-", "cove-media-").any { name.startsWith(it,true) })
        throw BackupIssue("A backup record has an unexpected name. Check for renamed or incomplete files.")
    return false
}

/** Use only validated names. Never follow an href from a provider. Unknown lengths
 * stay unknown. A partial or ambiguous response cannot support a storage report. */
internal fun parseStorageListing(xml: String): Map<String, Long> {
    require(!xml.contains("<!DOCTYPE",true))
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
    parser.setInput(xml.reader())
    val result = mutableMapOf<String,Long>()
    var inResponse = false
    var href: String? = null
    var size: Long? = null
    var failed = false
    var root = false
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        val tag = parser.name?.substringAfter(':') ?: continue
        if (parser.eventType == XmlPullParser.START_TAG) {
            if (parser.depth == 1) {
                require(tag == "multistatus" && !root)
                root = true
            }
            when {
                tag == "response" -> {
                    require(!inResponse && parser.depth == 2)
                    inResponse = true
                    href = null
                    size = null
                    failed = false
                }
                inResponse && tag == "href" && parser.depth == 3 -> {
                    require(href == null)
                    href = parser.nextText().trim()
                }
                inResponse && tag == "getcontentlength" -> {
                    val bytes = parser.nextText().trim()
                    if (bytes.isNotEmpty()) {
                        val parsed = bytes.toLong()
                        require(parsed >= 0 && (size == null || size == parsed))
                        size = parsed
                    }
                }
                inResponse && tag == "status" -> {
                    val code = parser.nextText().trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
                    if (code !in 200..299) failed = true
                }
            }
        } else if (parser.eventType == XmlPullParser.END_TAG && tag == "response") {
            require(inResponse)
            inResponse = false
            val name = android.net.Uri.decode(requireNotNull(href).substringAfterLast('/'))
            if (isStorageRecord(name)) {
                if (failed || result.put(name,size ?: -1) != null)
                    throw BackupIssue("WebDAV returned an incomplete or duplicate record. Check the folder and try again.")
            }
        }
    }
    require(root && !inResponse)
    return result
}
