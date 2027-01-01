package app.cove

import androidx.core.net.toUri
import java.io.InterruptedIOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication() as CoveApp
    private val data = linkedMapOf<String,String>()
    private fun hash(content: String) = fingerprint(content.byteInputStream()).first
    private fun row(name: String, body: String = name): JSONObject {
        val path = "media/$name"
        data[path] = body
        return JSONObject().put("name",name).put("path",path).put("sha256",hash(body))
            .put("size",body.toByteArray().size).put("creator","Alex").put("title","Spring")
            .put("source","https://example.com/watch/7?private=key#token").put("created",1234567890000L)
            .put("settings","untrusted").put("uri","content://elsewhere/other")
    }
    private fun check(vararg rows: JSONObject, change: () -> Unit = {}): ArchiveCheck {
        data["metadata.json"] = JSONObject().put("files",JSONArray(rows.toList())).toString()
        data["SHA256SUMS"] = data.entries.filter { it.key != "SHA256SUMS" }
            .joinToString("\n") { hash(it.value) + "  " + it.key }
        change()
        val files = data.keys.map { path ->
            val uri = "content://test/archive".toUri().buildUpon().appendPath(path).build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { data.getValue(path).byteInputStream() }
            FolderFile(uri,path.substringAfterLast('/'),if (path.endsWith(".jpg")) "image/jpeg" else "text/plain",path)
        }
        return app.checkArchiveFolder(files.asSequence(),{ true }) { _,_ -> }
    }

    @Test fun userSelectionLinksOnlyGrantedFilesAndRetainsSafeMetadata() {
        val archive = check(row("first.jpg"),row("other.jpg"),row("copy.jpg","first.jpg"),row("file.apk")).archive!!
        val plan = app.reviewArchive(archive,emptyList()) { true }
        assertTrue(app.library.entries.value.isEmpty())
        assertEquals(1,plan.duplicates)
        assertEquals(1,plan.unreadable)
        assertEquals(2,plan.additions.size)
        val entry = plan.additions.last()
        assertEquals("other.jpg",entry.name)
        assertEquals(archive.files.getValue("media/other.jpg").file.uri.toString(),entry.uri)
        assertEquals("{}",entry.settings)
        assertFalse(entry.metadata.contains("untrusted"))
        assertEquals("Alex",entry.creator)
        assertEquals("Spring",entry.title)
        assertEquals("https://example.com/watch/7",entry.source)
        assertEquals(1234567890000L,entry.created)
        val selected = FolderReview(plan.before,emptyList(),listOf(entry),0,0)
        app.recheckArchiveIndex(archive) { true }
        app.checkFolderReview(selected,true,{ true }) {}
        app.library.applyFolderReview(selected,true)
        assertEquals("other.jpg",app.library.entries.value.single().name)
        val next = app.reviewArchive(archive,app.library.entries.value) { true }
        assertEquals("first.jpg",next.additions.single().name)
        assertThrows(BackupIssue::class.java) { app.library.applyFolderReview(selected,true) }
    }

    @Test fun invalidOrUnlistedMetadataCannotAuthorizeLinking() {
        assertNull(check(row("lake.jpg")) { data["metadata.json"] = "changed" }.archive)
        assertNull(check(row("lake.jpg")) { data["media/lake.jpg"] = "changed" }.archive)
        val original = row("lake.jpg")
        for ((key,value) in listOf("name" to "different.jpg","size" to 20,"path" to "../lake.jpg","sha256" to hash("bad"))) {
            val archive = check(JSONObject(original.toString()).put(key,value)).archive!!
            assertThrows(BackupIssue::class.java) { app.reviewArchive(archive, emptyList()) { true } }
        }
        val duplicate = check(original,original).archive!!
        assertThrows(BackupIssue::class.java) { app.reviewArchive(duplicate,emptyList()) { true } }
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun changedIndexOrMediaAndCancellationAreCaughtBeforeLinking() {
        val archive = check(row("lake.jpg")).archive!!
        val plan = app.reviewArchive(archive,emptyList()) { true }
        assertThrows(InterruptedIOException::class.java) { app.reviewArchive(archive,emptyList()) { false } }
        data["media/lake.jpg"] = "new!.jpg"
        assertThrows(BackupIssue::class.java) { app.checkFolderReview(plan,true,{true}) {} }
        val original = data.getValue("metadata.json")
        data["metadata.json"] = original.replace("Alex","John")
        assertThrows(BackupIssue::class.java) { app.recheckArchiveIndex(archive) { true } }
        data["metadata.json"] = original
        data["SHA256SUMS"] = hash("anything") + "  media/lake.jpg"
        assertThrows(BackupIssue::class.java) { app.recheckArchiveIndex(archive) { true } }
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun realArchiveRowsAndUnlistedFilesUseOnlyTheVerifiedDocuments() {
        val body = "archived"
        val name = "sunset.jpg"
        val path = "media/$name"
        data[path] = body
        data["description.txt"] = "A description"
        val media = LibraryEntry(8,"content://old/gallery/8",name,"image/jpeg",body.length.toLong(),
            hash(body),"https://example.org/8?token=private",3456789L,"{}",
            JSONObject().put("creator","Alex").put("collection","Sea").put("title","Sunset").toString())
        val report = check(media.json().put("path",path)) { data["media/extra.jpg"] = "not listed" }
        assertEquals(1,report.extras)
        val linked = app.reviewArchive(report.archive!!,emptyList()) { true }.additions.single()
        assertEquals("Sunset",linked.title)
        assertEquals("Sea",linked.collection)
        assertEquals("Alex",linked.creator)
        assertEquals("https://example.org/8",linked.source)
        assertEquals(media.created,linked.created)
        assertNotEquals(media.uri,linked.uri)
    }

    @Test fun metadataHasAnIndependentSizeLimitAndRejectsDuplicateFields() {
        val valid = row("lake.jpg")
        val archive = check(valid).archive!!
        fun metadata(bytes: String): VerifiedArchive {
            data["metadata.json"] = bytes
            val record = archive.files.getValue("metadata.json")
            return VerifiedArchive(archive.manifest,archive.files + ("metadata.json" to record.copy(
                sha = hash(bytes),size = bytes.toByteArray().size.toLong())))
        }
        for (value in listOf("""{"files":[$valid],"files":[]}""",
                """{"files":[${valid.toString().dropLast(1)},"size":8}]}""",
                """{"files":[$valid]}{}"""," ".repeat(4 * 1024 * 1024 + 1))) {
            val altered = metadata(value)
            assertThrows(BackupIssue::class.java) { app.reviewArchive(altered, emptyList()) { true } }
        }
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun sourceMustBeAnOrdinaryWebLink() {
        for (value in listOf("file:///tmp/no","javascript:test","https://user:pass@host/path","content://test/a",
            "https://invalid:99000/path","https://host/\nbad","http://","")) assertEquals("",archiveSource(value))
        assertEquals("https://site.example/sample",archiveSource("https://site.example/sample?q=1#section"))
    }
}
