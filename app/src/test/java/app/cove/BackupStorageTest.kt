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
        shadow.setNextDatabaseIdForInserts(41)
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
        assertTrue(Shadows.shadowOf(app.contentResolver).deletedUris.isEmpty())
    }

    @Test fun verifyRejectsTruncatedZipWithoutWritingFiles() {
        val (app, out) = register(truncated = true)
        assertThrows(Exception::class.java) { BackupJobs.verifyZip(app, settings, input, "", { true }) {} }
        assertTrue(app.library.entries.value.isEmpty())
        assertEquals(0, out.size())
        assertTrue(Shadows.shadowOf(app.contentResolver).deletedUris.isEmpty())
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
        assertTrue(Shadows.shadowOf(app.contentResolver).deletedUris.contains(output))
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
