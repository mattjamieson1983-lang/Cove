package app.cove

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

internal data class ExportFile(val row: LibraryEntry, val name: String)
internal data class FolderExport(val files: List<ExportFile>, val bytes: Long)

internal fun planFolderExport(rows: List<LibraryEntry>): FolderExport {
    if (rows.isEmpty() || rows.size > 10_000) throw BackupIssue("Select between 1 and 10,000 files.")
    var total = 0L
    val checksum = Regex("[0-9a-f]{64}")
    val files = rows.mapIndexed { index,row ->
        if (row.health != "Verified" || !checksum.matches(row.sha256) || row.size < 0)
            throw BackupIssue("Verify the selection first. Only verified files can be copied.")
        if (Long.MAX_VALUE - total < row.size) throw BackupIssue("Select fewer files.")
        total += row.size
        val extension = row.name.substringAfterLast('.',"").takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) }
        val base = if (extension == null) row.name.cleanPart() else row.name.substringBeforeLast('.').cleanPart() + "." + extension
        val name = (index+1).toString().padStart(5,'0') + "-" + base
        require(safeArchivePart(name))
        ExportFile(row,name)
    }
    return FolderExport(files,total)
}

internal interface ExportDocument {
    val name: String
    fun output(): OutputStream
    fun input(): InputStream
    fun discard()
}

/** A manifest is only written after every destination has been read back. */
internal fun copyExport(plan: FolderExport, active: () -> Boolean, status: (String) -> Unit,
    source: (LibraryEntry) -> InputStream, create: (String,String) -> ExportDocument) {
    fun checkActive() { if (!active()) throw InterruptedIOException() }
    val hashes = linkedMapOf<String,String>()
    require(plan.files.isNotEmpty())
    val buffer = ByteArray(128*1024)
    fun copy(file: ExportDocument, sha: String, length: Long, input: () -> InputStream) {
        try {
            checkActive()
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            input().use { src ->
                file.output().use { out ->
                    while (true) {
                        checkActive()
                        val n = src.read(buffer)
                        if (n < 0) break
                        if (n > length - bytes) throw BackupIssue("A file grew. Verify the selection and try again.")
                        out.write(buffer,0,n)
                        digest.update(buffer,0,n)
                        bytes += n
                    }
                }
            }
            checkActive()
            if (bytes != length || digest.hexDigest() != sha)
                throw BackupIssue("A source changed. Verify the selection and try again.")
            val actual = file.input().use { fingerprint(it) { !active() } }
            checkActive()
            if (actual.first != sha || actual.second != length)
                throw BackupIssue("The exported copy failed verification. Try another folder.")
        } catch (problem: Exception) {
            runCatching { file.discard() }
            checkActive()
            throw problem
        }
    }
    plan.files.forEachIndexed { i,item ->
        checkActive()
        status("Copying and checking file ${i+1} of ${plan.files.size}")
        val file = create(item.name,item.row.type)
        if (file.name != item.name) {
            runCatching { file.discard() }
            throw BackupIssue("This provider changes file names. Choose another folder.")
        }
        copy(file,item.row.sha256,item.row.size) { source(item.row) }
        hashes[file.name] = item.row.sha256
    }
    val manifest = buildString {
        hashes.forEach { (name,sha) -> append(sha).append("  ").append(name).append('\n') }
    }.encodeToByteArray()
    checkActive()
    status("Saving and checking SHA256SUMS")
    val sums = create("SHA256SUMS","application/octet-stream")
    if (sums.name !in listOf("SHA256SUMS","SHA256SUMS.bin")) {
        runCatching { sums.discard() }
        throw BackupIssue("This provider changed the checksum file name. Choose another folder.")
    }
    copy(sums,fingerprint(manifest.inputStream()).first,manifest.size.toLong()) { manifest.inputStream() }
}

internal fun Context.exportVerifiedFolder(tree: Uri, plan: FolderExport,
    active: () -> Boolean, status: (String) -> Unit): String {
    require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
    val shortage = TransferStorage(this,cacheDir,tree.toString()).issue(0,plan.bytes,0)
    if (shortage.isNotEmpty()) throw BackupIssue(shortage)
    val root = DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    val resolver = contentResolver
    fun name(document: Uri): String =
        checkNotNull(resolver.query(document,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)).use {
            check(it.moveToFirst())
            checkNotNull(it.getString(0))
        }
    val used = hashSetOf(DocumentsContract.getDocumentId(root))
    val originals = plan.files.mapTo(hashSetOf()) { it.row.uri.toUri() }
    for (original in originals) {
        if (original.authority == root.authority && DocumentsContract.isDocumentUri(this,original))
            used.add(DocumentsContract.getDocumentId(original))
    }
    fun fresh(parent: Uri, type: String, label: String): Uri {
        if (!active()) throw InterruptedIOException()
        val uri = checkNotNull(DocumentsContract.createDocument(resolver,parent,type,label))
        if (uri.scheme != "content" || uri.authority != root.authority || uri in originals ||
            !used.add(DocumentsContract.getDocumentId(uri)))
            throw BackupIssue("The folder provider did not create a new document.")
        return uri
    }
    val label = "Cove-export-" + UUID.randomUUID().toString().take(12)
    val folder = fresh(root,Document.MIME_TYPE_DIR,label)
    if (name(folder) != label) throw BackupIssue("This provider changes folder names. Choose another folder.")
    copyExport(plan,active,status,{ openBackup(it.uri.toUri()) }) { filename,mime ->
        val document = fresh(folder,mime.ifBlank { "application/octet-stream" },filename)
        val actual = name(document)
        object : ExportDocument {
            override val name = actual
            override fun output() = checkNotNull(resolver.openOutputStream(document,"w"))
            override fun input() = openBackup(document)
            override fun discard() { DocumentsContract.deleteDocument(resolver,document) }
        }
    }
    return label
}
