package app.cove

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderRecoveryTest {
    class FolderProvider : ContentProvider() {
        var loading = false
        var failed = false
        override fun onCreate() = true
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?) = error("Unexpected insert")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = error("Unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = error("Unexpected update")
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            args: Array<out String>?, sort: String?): MatrixCursor {
            val id = DocumentsContract.getDocumentId(uri)
            check(DocumentsContract.getTreeDocumentId(uri) == "root")
            return MatrixCursor(checkNotNull(projection)).apply {
                extras = Bundle().apply {
                    putBoolean(DocumentsContract.EXTRA_LOADING, loading)
                    if (failed) putString(DocumentsContract.EXTRA_ERROR, "Failed")
                }
                when (id) {
                    "root" -> {
                        addRow(arrayOf("a","top.jpg","image/jpeg"))
                        addRow(arrayOf("nested","folder", Document.MIME_TYPE_DIR))
                        addRow(arrayOf("ignore","installer.apk","application/vnd.android.package-archive"))
                    }
                    "nested" -> {
                        addRow(arrayOf("root","loop",Document.MIME_TYPE_DIR))
                        addRow(arrayOf("a","alias.jpg","image/jpeg"))
                        addRow(arrayOf("b","nested.MKV","application/octet-stream"))
                    }
                    else -> error(id)
                }
            }
        }
    }

    @Test fun folderEnumerationUsesOnlyTheSelectedTreeAndDetectsIncompleteListings() {
        val provider = Robolectric.setupContentProvider(FolderProvider::class.java,"cove.scan")
        val tree = DocumentsContract.buildTreeDocumentUri("cove.scan","root")
        fun contents(nested: Boolean) = app.folderFiles(tree,nested) { true }.toList()
        assertEquals("top.jpg",contents(false).single().name)
        val recursive = contents(true)
        assertEquals(listOf("top.jpg","nested.MKV"),recursive.map { it.name })
        assertEquals(listOf("a","b"),recursive.map { DocumentsContract.getDocumentId(it.uri) })
        assertTrue(recursive.all { DocumentsContract.getTreeDocumentId(it.uri) == "root" })
        provider.loading = true
        assertThrows(BackupIssue::class.java) { contents(true) }
        provider.loading = false
        provider.failed = true
        assertThrows(BackupIssue::class.java) { contents(true) }
        assertThrows(InterruptedIOException::class.java) { app.folderFiles(tree,true) { false }.toList() }
    }

    private val app get() = RuntimeEnvironment.getApplication() as CoveApp
    private val bytes = "identical original bytes"
    private val old = LibraryEntry(0,"content://before/1","lake.jpg","image/jpeg",
        bytes.length.toLong(),fingerprint(bytes.byteInputStream()).first,
        "https://example.org/private?token=anything",1000,"{}",
        """{"favorite":true,"tags":"sunrise","creator":"Jamie"}""","Missing",2000)

    private fun file(id: String, content: String?, name: String = "$id.jpg"): FolderFile {
        val uri = Uri.parse("content://after/$id")
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            content?.byteInputStream() ?: throw FileNotFoundException(id)
        }
        return FolderFile(uri,name,"image/jpeg")
    }

    private fun scan(vararg files: FolderFile) = app.scanLibraryFolder(app.library.entries.value,files.asSequence(),{ true }) {}

    @Test fun movedCopiesRetainMetadataAndLinkOnlySelectedNewMedia() {
        val before = DownloadsProvider.install(authority = "before")
        val after = DownloadsProvider.install(authority = "after")
        app.library.importLinked(listOf(old, old.copy(uri = "content://before/2",health = "Unavailable")))
        val moved = file("renamed",bytes)
        val plan = scan(file("fake","different",old.name),moved,file("copy",bytes),file("gone",null))
        assertEquals(2,plan.reconnectCount)
        assertEquals(1,plan.duplicates)
        assertEquals(1,plan.unreadable)
        assertEquals(old.name,plan.additions.single().name)
        val ids = app.library.entries.value.map { it.id }
        app.checkFolderReview(plan,false,{ true }) {}
        app.library.applyFolderReview(plan,false)
        assertEquals(ids,app.library.entries.value.map { it.id })
        for (row in app.library.entries.value) {
            assertEquals(moved.uri.toString(),row.uri)
            assertEquals(old.name,row.name)
            assertEquals(old.source,row.source)
            assertEquals("Verified",row.health)
            assertEquals(old.metadata,row.metadata)
        }
        val second = scan(moved,file("other","new"))
        assertEquals(0,second.reconnectCount)
        assertEquals(1,second.duplicates)
        app.checkFolderReview(second,true,{ true }) {}
        app.library.applyFolderReview(second,true)
        assertEquals(3,app.library.entries.value.size)
        assertEquals("other.jpg",app.library.entries.value.first().name)
        assertTrue(before.deleted.isEmpty() && after.deleted.isEmpty())
    }

    @Test fun changedCatalogOrMediaCannotBeCommittedFromStaleReview() {
        app.library.importLinked(listOf(old))
        val moved = file("renamed",bytes)
        val review = scan(moved)
        file("renamed","now different")
        assertThrows(BackupIssue::class.java) {
            app.checkFolderReview(review,false,{ true }) {}
        }
        app.library.edit(setOf(app.library.entries.value.single().id),tags = "edited")
        assertThrows(BackupIssue::class.java) { app.library.applyFolderReview(review,false) }
        val row = app.library.entries.value.single()
        assertEquals("edited",row.tags)
        assertEquals(old.uri,row.uri)
    }

    @Test fun aNearMatchOrChangedOriginalNeverReplacesAFile() {
        app.library.importLinked(listOf(old.copy(health = "Changed")))
        val review = scan(file("different","a".repeat(bytes.length),old.name),file("other",bytes))
        assertTrue(review.matches.isEmpty())
        assertEquals(1,review.additions.size)
        assertEquals(1,review.duplicates)
        assertTrue(isLibraryDocument("clip.MKV","application/octet-stream"))
        assertFalse(isLibraryDocument("payload.apk","application/vnd.android.package-archive"))
        assertThrows(InterruptedIOException::class.java) {
            app.scanLibraryFolder(emptyList(),sequenceOf(file("1",bytes)),{ false }) {}
        }
    }

    @Test fun sameSizeAndNameCannotImpersonateMissingMedia() {
        app.library.importLinked(listOf(old))
        val near = file("sameName","a".repeat(bytes.length),old.name)
        val plan = scan(near)
        assertEquals(0,plan.reconnectCount)
        assertEquals(near.uri.toString(),plan.additions.single().uri)
        assertEquals("Missing",app.library.entries.value.single().health)
    }

    @Test fun reportOmitsPrivateLocationsAndAddsOptionalHostOnly() {
        fun report(include: Boolean): JSONObject {
            val buffer = ByteArrayOutputStream()
            writeLibraryReport(buffer,listOf(old),ReportFormat.JSON,include)
            val text = buffer.toString("UTF-8")
            assertFalse(text.contains("before/1"))
            assertFalse(text.contains("private"))
            assertFalse(text.contains("anything"))
            return JSONObject(text).getJSONArray("items").getJSONObject(0)
        }
        val simple = report(false)
        assertFalse(simple.has("creator"))
        assertFalse(simple.has("sourceHost"))
        assertEquals(old.sha256,simple.getString("sha256"))
        assertEquals(old.size,simple.getLong("sizeBytes"))
        assertEquals("1970-01-01T00:00:02Z",simple.getString("checkedUTC"))
        assertEquals("example.org",report(true).getString("sourceHost"))
    }

    @Test fun spreadsheetOutputProtectsQuotedAndMultilineNames() {
        val output = ByteArrayOutputStream()
        val suspicious = old.copy(name = "\t=SUM(1,2)\n\"quote\".jpg")
        writeLibraryReport(output,listOf(suspicious),ReportFormat.CSV,false)
        val text = output.toString("UTF-8")
        assertEquals(2,text.lines().filter(String::isNotBlank).size)
        assertTrue(text.contains("\"' =SUM(1,2) \"\"quote\"\".jpg\""))
        assertFalse(text.contains("example.org"))
        assertThrows(InterruptedIOException::class.java) {
            writeLibraryReport(ByteArrayOutputStream(),listOf(old),ReportFormat.JSON,false) { false }
        }
    }
}
