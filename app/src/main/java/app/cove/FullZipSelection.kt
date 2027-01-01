package app.cove

import android.net.Uri
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import org.json.JSONObject

internal class FullZipCatalog(
    val document: Uri?, val remoteName: String, val rows: List<SnapshotChoice>, val digest: String
)

private fun JSONObject.choice(position: Int, bytes: Long, sha: String) =
    SnapshotChoice(position, getString("name"), optString("title"), optString("creator"),
        optString("collection"), bytes, sha)

/** The first pass verifies the whole backup before showing any names. The second
 * pass must match the original byte stream, including metadata and the directory. */
internal fun BackupArchive.catalog(input: InputStream, document: Uri?, remoteName: String): FullZipCatalog {
    val digest = MessageDigest.getInstance("SHA-256")
    val rows = mutableListOf<SnapshotChoice>()
    read(DigestInputStream(input,digest)) { info, bytes, sha ->
        rows.add(info.choice(rows.size,bytes,sha))
        VerificationSink
    }
    return FullZipCatalog(document,remoteName,rows,digest.hexDigest())
}

internal fun BackupArchive.readSelected(input: InputStream, catalog: FullZipCatalog,
    selection: List<SnapshotChoice>, stage: (JSONObject,Long,String) -> OutputStream) {
    require(selection.isNotEmpty())
    val chosen = selection.associateBy { it.position }
    require(chosen.size == selection.size && selection.all { catalog.rows.getOrNull(it.position) == it })
    val digest = MessageDigest.getInstance("SHA-256")
    var position = 0
    var staged = 0
    fun changed(): Nothing = throw BackupIssue("This ZIP changed. Choose the files again.")
    read(DigestInputStream(input,digest)) { info, size, sha ->
        val index = position++
        val selected = chosen[index]
        if (selected == null) VerificationSink else {
            if (selected != info.choice(index,size,sha)) changed()
            staged++
            stage(info,size,sha)
        }
    }
    if (staged != chosen.size || position != catalog.rows.size || digest.hexDigest() != catalog.digest)
        changed()
}
