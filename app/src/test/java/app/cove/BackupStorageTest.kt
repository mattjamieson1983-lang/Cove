package app.cove

import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupStorageTest {
    private val settings = BackupSettings("", "", "", "", "", false)
    private val input = Uri.parse("content://sample/cove.zip")
    private val output get() = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "42")
    private lateinit var downloads: DownloadsProvider
    private val bytes = "image".toByteArray()

    private fun register(truncated: Boolean = false): Pair<CoveApp, ByteArrayOutputStream> {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val shadow = Shadows.shadowOf(app.contentResolver)
        ShadowStatFs.registerStats(Environment.getExternalStorageDirectory(), 900_000, 800_000, 800_000)
        ShadowStatFs.registerStats(app.cacheDir, 900_000, 800_000, 800_000)
        val source = ByteArrayOutputStream()
        val metadata = JSONObject().put("name", "lake.jpg").put("title", "Lake").put("creator", "Jane")
            .put("source", "https://library.example/photos/lake?token=redact")
            .put("uri", "file:///never-used")
        val sha = fingerprint(bytes.inputStream()).first
        BackupArchive("").write(source, listOf(BackupItem(metadata, bytes.size.toLong(), sha) { bytes.inputStream() }))
        val bag = source.toByteArray()
        shadow.registerInputStream(input, (if (truncated) bag.copyOf(bag.size - 8) else bag).inputStream())
        val out = ByteArrayOutputStream()
        downloads = DownloadsProvider.install(42)
        shadow.registerOutputStream(output, out)
        shadow.registerInputStreamSupplier(output) { out.toByteArray().inputStream() }
        return app to out
    }

    @Test fun fullVerificationChecksContentsWithoutStagingMedia() {
        val (app, out) = register()
        val verified = BackupJobs.verifyZip(app, settings, input, "", { true }) {}
        assertEquals(VerifiedZip(1, bytes.size.toLong(), false), verified)
        assertTrue(app.library.entries.value.isEmpty())
        assertEquals(0, out.size())
        assertTrue(downloads.deleted.isEmpty())
    }

    @Test fun verifyRejectsTruncatedZipWithoutWritingFiles() {
        val (app, out) = register(truncated = true)
        assertThrows(Exception::class.java) { BackupJobs.verifyZip(app, settings, input, "", { true }) {} }
        assertTrue(app.library.entries.value.isEmpty())
        assertEquals(0, out.size())
        assertTrue(downloads.deleted.isEmpty())
    }

    @Test fun verifyEncryptedAppDataNeverAppliesItAndRequiresCorrectPassword() {
        val (app, out) = register()
        val key = "not-a-real-key"
        val blob = ByteArrayOutputStream()
        BackupArchive(key).write(blob, emptyList(), JSONObject().put("settings", "fixture"))
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(input) { blob.toByteArray().inputStream() }
        fun verify(password: String) = BackupJobs.verifyZip(app,
            BackupSettings("","","","",password,true),input,"",{true}) {}
        assertThrows(Exception::class.java) { verify("wrong-password") }
        assertEquals(VerifiedZip(0,0,true),verify(key))
        assertEquals(0,out.size())
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun encryptedZipSelectionRestoresOnlyTheChosenFile() {
        val (app, out) = register()
        val password = "temporary-password"
        val encrypted = BackupSettings("","","","",password,true)
        val stream = ByteArrayOutputStream()
        val items = listOf("lake", "hill", "cliffs").map { name ->
            BackupItem(JSONObject().put("name","$name.jpg").put("creator","Sam"),name.length.toLong(),
                fingerprint(name.byteInputStream()).first) { name.byteInputStream() }
        }
        BackupArchive(password).write(stream,items,JSONObject().put("settings","never apply this"))
        val zip = Uri.parse("content://sample/encrypted.zip")
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(zip) { stream.toByteArray().inputStream() }
        val index = BackupJobs.browseZip(app,encrypted,zip,"",{true}) {}
        assertEquals(3,index.rows.size)
        assertTrue(index.rows[1].matches("sam"))
        assertEquals(0,out.size())
        assertTrue(app.library.entries.value.isEmpty())
        val result = BackupJobs.restoreZipSelection(app,encrypted,index,listOf(index.rows[1]),{true}) {}
        assertEquals("Restored 1 file to Downloads/Cove/Restored.",result)
        assertEquals("hill",out.toString("UTF-8"))
        assertEquals(1,app.library.entries.value.size)
        assertEquals("Sam",app.library.entries.value.single().creator)
    }

    @Test fun substitutionOfUnselectedBytesAlsoAbortsAndDiscardsPendingFiles() {
        val (app, _) = register()
        fun makeZip(text: String): ByteArray {
            val stream = ByteArrayOutputStream()
            val items = listOf("pick",text).map { name ->
                BackupItem(JSONObject().put("name","$name.jpg"),name.length.toLong(),
                    fingerprint(name.byteInputStream()).first) { name.byteInputStream() }
            }
            BackupArchive("").write(stream,items)
            return stream.toByteArray()
        }
        var current = makeZip("first")
        val zip = Uri.parse("content://sample/replaced.zip")
        val resolver = Shadows.shadowOf(app.contentResolver)
        resolver.registerInputStreamSupplier(zip) { current.inputStream() }
        val catalog = BackupJobs.browseZip(app,settings,zip,"",{true}) {}
        val row = catalog.rows.first()
        assertThrows(IllegalArgumentException::class.java) {
            BackupJobs.restoreZipSelection(app,settings,catalog,listOf(row,row),{true}) {}
        }
        current = makeZip("other")
        assertThrows(BackupIssue::class.java) {
            BackupJobs.restoreZipSelection(app,settings,catalog,listOf(row),{true}) {}
        }
        assertTrue(app.library.entries.value.isEmpty())
        assertTrue(output in downloads.deleted)
    }

    @Test fun corruptZipNeverReachesPreview() {
        val (app, out) = register(truncated = true)
        assertThrows(Exception::class.java) { BackupJobs.browseZip(app,settings,input,"",{true}) {} }
        assertEquals(0,out.size())
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun restoresAuthenticatedMediaToNewUri() {
        val (app, out) = register()
        BackupJobs.restore(app, settings, input, "", { true }) {}
        val row = app.library.entries.value.single()
        assertEquals("Lake", row.title)
        assertEquals("Jane", row.creator)
        assertEquals("https://library.example/photos/lake", row.source)
        assertEquals(output.toString(), row.uri)
        assertEquals("Verified", row.health)
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test fun truncatedBagDiscardsPendingFilesAndCatalogEntries() {
        val (app, _) = register(truncated = true)
        assertThrows(Exception::class.java) { BackupJobs.restore(app, settings, input, "", { true }) {} }
        assertTrue(app.library.entries.value.isEmpty())
        assertTrue(output in downloads.deleted)
    }

    @Test fun webDavAcceptsOnlyFilesInSelectedHttpsFolder() {
        val base = "https://nas.example:8843/dav/My%20Library"
        assertEquals("$base/backup.zip", davLocation("$base/", "backup.zip").toString())
        for (bad in listOf("http://example.org", "https://un:pw@example.org", "$base#fragment", "$base?token=secret",
            "$base/../other")) {
            assertThrows(BackupIssue::class.java) { davLocation(bad, "backup.zip") }
        }
        for (name in listOf("../backup.zip", "//other/backup.zip", "other%2Fbackup.zip", ".hidden.zip", "not-zip")) {
            assertThrows(BackupIssue::class.java) { davLocation(base, name) }
        }
    }
}
