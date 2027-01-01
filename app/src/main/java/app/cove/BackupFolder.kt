package app.cove

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Xml
import androidx.core.net.toUri
import java.io.*
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser

internal fun BackupSettings.folder(context: Context): BackupFolder =
    if (remote) WebDavFolder(this) else TreeFolder(context, tree.toUri())

internal fun BackupSettings.snapshotKey(): String {
    val location = if (remote) endpoint.trimEnd('/') + "\n" + username else tree
    return "snapshot-" + fingerprint(location.byteInputStream()).first
}

private class TreeFolder(context: Context, private val tree: Uri) : BackupFolder {
    private val resolver = context.contentResolver
    private val root = DocumentsContract.getTreeDocumentId(tree)
    private val dir = DocumentsContract.buildDocumentUriUsingTree(tree, root)
    private val documents by lazy { listDocuments() }
    private fun listDocuments(): MutableMap<String,Pair<Uri,Long>> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        val fields = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE)
        val entries = mutableMapOf<String, Pair<Uri, Long>>()
        checkNotNull(resolver.query(query, fields, null, null, null)).use { c ->
            if (c.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || c.extras.containsKey(DocumentsContract.EXTRA_ERROR))
                throw BackupIssue("This folder listing is incomplete. Check the provider and try again.")
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                if (!name.startsWith("cove-") || !name.endsWith(".zip")) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(1))
                val bytes = if (c.isNull(2)) -1L else c.getLong(2)
                if (entries.put(name, uri to bytes) != null) throw BackupIssue("This folder contains duplicate backup names.")
            }
        }
        return entries
    }

    override fun put(name: String, write: (OutputStream) -> Unit) {
        check(name !in documents)
        val uri = checkNotNull(DocumentsContract.createDocument(resolver, dir, "application/zip", name))
        try {
            checkNotNull(resolver.openOutputStream(uri, "w")).use(write)
            val fields = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE)
            checkNotNull(resolver.query(uri, fields, null, null, null)).use {
                if (!it.moveToFirst() || it.getString(0) != name)
                    throw BackupIssue("This provider changes file names. Use another folder or a full backup.")
                documents[name] = uri to if (it.isNull(1)) -1L else it.getLong(1)
            }
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw error
        }
    }

    override fun read(name: String, consume: (InputStream) -> Unit) {
        val uri = documents[name]?.first ?: throw BackupIssue("Missing $name. Check the backup folder.")
        checkNotNull(resolver.openInputStream(uri)).use(consume)
    }
    override fun size(name: String) = documents[name]?.second
    override fun snapshots() = documents.keys.filter { snapshotName.matches(it) }.sortedDescending()
    override fun syncBatches() = documents.keys.filter { syncBatchName.matches(it) }.sorted()
    override fun inventory() = listDocuments().filterKeys(::isStorageRecord).mapValues { it.value.second }
}

private class WebDavFolder(private val settings: BackupSettings) : BackupFolder {
    override fun put(name: String, write: (OutputStream) -> Unit) = DavTarget(settings, name).save(write)
    override fun read(name: String, consume: (InputStream) -> Unit) = DavTarget(settings, name).read(consume)
    override fun size(name: String) = DavTarget(settings, name).size()

    override fun snapshots() = parseSnapshotNames(listing(),snapshotName)
    override fun syncBatches() = parseSnapshotNames(listing(),syncBatchName)
    override fun inventory() = parseStorageListing(listing(true))

    private fun listing(sizes: Boolean = false): String {
        val directory = davLocation(settings.endpoint, "probe.zip").resolve(".").toASCIIString()
        val length = if (sizes) "<d:getcontentlength/>" else ""
        val body = """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/>$length</d:prop></d:propfind>"""
        val request = Request.Builder().url(directory).header("Depth", "1")
            .method("PROPFIND", body.toRequestBody("application/xml".toMediaType()))
        if (settings.username.isNotEmpty() || settings.secret.isNotEmpty()) {
            require(':' !in settings.username)
            request.header("Authorization", Credentials.basic(settings.username, settings.secret, Charsets.UTF_8))
        }
        client.newCall(request.build()).execute().use { response ->
            if (response.code != 207) throw BackupIssue("Can’t list this WebDAV folder. Check PROPFIND support and credentials.")
            val input = checkNotNull(response.body).byteStream()
            val xml = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (xml.size() + n > 8_000_000) throw BackupIssue("Folder listing too large. Choose a smaller folder.")
                xml.write(buffer, 0, n)
            }
            return xml.toString("UTF-8")
        }
    }
    companion object {
        private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
    }
}

internal fun parseSnapshotNames(xml: String, pattern: Regex = snapshotName): List<String> {
    require(!xml.contains("<!DOCTYPE", true))
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(xml.reader())
    val names = mutableSetOf<String>()
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.eventType == XmlPullParser.START_TAG && parser.name.substringAfter(':') == "href") {
            // Only the validated basename is used. All operations stay in the configured directory.
            val candidate = parser.nextText().substringAfterLast('/')
            if (pattern.matches(candidate)) names.add(candidate)
        }
    }
    return names.sortedDescending()
}
