package app.cove

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import java.io.InterruptedIOException
import java.util.ArrayDeque
import org.json.JSONObject

internal data class FolderFile(val uri: Uri, val name: String, val type: String, val path: String = name)
internal data class Reconnection(val file: LibraryEntry, val originals: List<LibraryEntry>)
internal class FolderReview(
    val before: List<LibraryEntry>, val matches: List<Reconnection>, val additions: List<LibraryEntry>,
    val duplicates: Int, val unreadable: Int
) {
    val reconnectCount = matches.sumOf { it.originals.size }
    val additionalBytes = additions.sumOf { it.size }
}

private fun checkScanning(active: () -> Boolean) {
    if (!active()) throw InterruptedIOException()
}

/** Only traverse child documents in the Android grant, without resolving paths on disk. */
internal fun Context.folderFiles(tree: Uri, recursive: Boolean, active: () -> Boolean) =
    treeDocuments(tree,recursive,false,active)

internal fun Context.treeDocuments(tree: Uri, recursive: Boolean, archive: Boolean,
    active: () -> Boolean): Sequence<FolderFile> = sequence {
    require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
    val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    val root = DocumentsContract.getTreeDocumentId(tree)
    val seen = mutableSetOf(root)
    val pending = ArrayDeque<Pair<String,String>>().apply { add(root to "") }
    var pathLength = 0L
    while (pending.isNotEmpty()) {
        checkScanning(active)
        val (directory, prefix) = pending.removeFirst()
        val listing = DocumentsContract.buildChildDocumentsUriUsingTree(tree, directory)
        val files = mutableListOf<FolderFile>()
        checkNotNull(contentResolver.query(listing, fields, null, null, null)).use { rows ->
            if (rows.extras.containsKey(DocumentsContract.EXTRA_ERROR))
                throw BackupIssue("The provider couldn’t list this folder. Check access and scan again.")
            if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
                throw BackupIssue("The folder is still loading. Try again when it is available.")
            while (rows.moveToNext()) {
                checkScanning(active)
                val id = rows.getString(0) ?: continue
                if (!seen.add(id)) continue
                if (seen.size > 100_000) throw BackupIssue("Choose a smaller folder with fewer than 100,000 entries.")
                val mime = rows.getString(2)
                val name = rows.getString(1) ?: continue
                val path = if (archive) prefix + name else name
                if (archive) {
                    pathLength += path.length
                    if (pathLength > 8_000_000 || path.length > 4096)
                        throw BackupIssue("Too many long paths. Choose a smaller archive folder.")
                    if (!safeArchivePart(name)) throw BackupIssue("The folder contains ambiguous file names.")
                }
                if (mime == Document.MIME_TYPE_DIR) {
                    if (recursive) pending.addLast(id to if (archive) "$path/" else "")
                    continue
                }
                val type = libraryMime(name, mime)
                if (!archive && (name.isBlank() || !isLibraryDocument(name, type))) continue
                files.add(FolderFile(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, type, path))
            }
        }
        yieldAll(files)
    }
}

internal fun Context.scanLibraryFolder(
    before: List<LibraryEntry>, files: Sequence<FolderFile>, active: () -> Boolean, progress: (Int) -> Unit
): FolderReview {
    val targets = before.filter { it.sha256.isNotEmpty() && it.health in setOf("Missing", "Unavailable") }
        .groupBy { it.sha256 to it.size }
    val known = before.mapTo(hashSetOf()) { it.sha256 to it.size }
    val knownUris = before.mapTo(hashSetOf()) { it.uri }
    val visited = hashSetOf<Pair<String,Long>>()
    val matches = mutableListOf<Reconnection>()
    val additions = mutableListOf<LibraryEntry>()
    var duplicates = 0
    var unreadable = 0
    for ((index, file) in files.withIndex()) {
        checkScanning(active)
        progress(index + 1)
        val identity = try {
            openBackup(file.uri).use { fingerprint(it) { !active() } }
        } catch (_: Exception) {
            checkScanning(active)
            unreadable++
            continue
        }
        if (!visited.add(identity)) { duplicates++; continue }
        val now = System.currentTimeMillis()
        val candidate = LibraryEntry(0, file.uri.toString(), file.name, file.type, identity.second,
            identity.first, "", now, "{}", JSONObject().put("engine", "Linked file")
                .put("collection", "Linked files").toString(), "Verified", now)
        val originals = targets[identity]
        when {
            originals != null -> matches.add(Reconnection(candidate, originals))
            identity in known || candidate.uri in knownUris -> duplicates++
            else -> additions.add(candidate)
        }
    }
    checkScanning(active)
    return FolderReview(before, matches, additions, duplicates, unreadable)
}

/** Check media again only for the rows about to be committed. A provider can change
 * the contents behind a document ID while the user is reviewing the scan. */
internal fun Context.checkFolderReview(review: FolderReview, addNew: Boolean, active: () -> Boolean, progress: (Int) -> Unit) {
    val files = review.matches.map { it.file } + if (addNew) review.additions else emptyList()
    require(files.isNotEmpty())
    files.forEachIndexed { i, row ->
        checkScanning(active)
        progress(i + 1)
        val identity = openBackup(row.uri.toUri()).use { fingerprint(it) { !active() } }
        if (identity.first != row.sha256 || identity.second != row.size)
            throw BackupIssue("A file changed after the scan. Scan again to review the new contents.")
    }
    checkScanning(active)
}

internal fun CoveApp.connectFolder(tree: Uri, review: FolderReview, addNew: Boolean,
    active: () -> Boolean, progress: (Int) -> Unit) {
    checkFolderReview(review, addNew, active, progress)
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    val prior = contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
    if (!prior) contentResolver.takePersistableUriPermission(tree, read)
    try {
        checkScanning(active)
        library.applyFolderReview(review, addNew)
    } catch (failure: Exception) {
        if (!prior) runCatching { contentResolver.releasePersistableUriPermission(tree, read) }
        throw failure
    }
}
