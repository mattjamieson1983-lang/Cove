package app.cove

import android.net.Uri
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class FolderExportTest {
    private val data = "test image data".encodeToByteArray()
    private val digest = fingerprint(data.inputStream()).first
    private val original = LibraryEntry(1L,"content://source/1","test.png","image/png",
        data.size.toLong(),digest,"",0L,"{}","{}","Verified")
    private val files = mutableMapOf<String,ByteArrayOutputStream>()
    private var damaged = ""
    private var active = true
    private fun create(filename: String, mime: String): ExportDocument {
        assertTrue(mime.isNotBlank())
        val bytes = ByteArrayOutputStream()
        assertNull(files.put(filename,bytes))
        return object : ExportDocument {
            override val name = filename
            override fun output() = bytes
            override fun input() = (if (name == damaged) byteArrayOf(1) else bytes.toByteArray()).inputStream()
            override fun discard() { files.remove(name) }
        }
    }
    private fun copy(rows: List<LibraryEntry> = listOf(original), source: ByteArray = data) =
        copyExport(planFolderExport(rows),{ active },{},{ source.inputStream() },::create)

    @Test fun exportsSeparateNumberedCopiesAndPortableChecksumFile() {
        copy(listOf(original,original.copy(id=2L),original.copy(id=3L,name="unsafe/name.png")))
        val sums = readChecksums(files.getValue("SHA256SUMS").toByteArray().inputStream()) { true }
        assertEquals(setOf("00001-test.png","00002-test.png","00003-unsafe_name.png"),sums.keys)
        for ((name,hash) in sums) {
            assertEquals(digest,hash)
            assertArrayEquals(data,files.getValue(name).toByteArray())
        }
    }

    @Test fun failedReadBackDiscardsOnlyThatCopyAndNeverPublishesManifest() {
        damaged = "00002-test.png"
        assertThrows(BackupIssue::class.java) { copy(listOf(original,original)) }
        assertEquals(setOf("00001-test.png"),files.keys)
    }

    @Test fun noManifestSurvivesAChangedSourceOrBrokenManifestReadback() {
        assertThrows(BackupIssue::class.java) { copy(source=data.copyOf().also { it[0]=0 }) }
        assertTrue(files.isEmpty())
        damaged = "SHA256SUMS"
        assertThrows(BackupIssue::class.java) { copy() }
        assertEquals(setOf("00001-test.png"),files.keys)
    }

    @Test fun interruptionAndUnknownOriginalsLeaveNoOutput() {
        assertThrows(BackupIssue::class.java) { copy(listOf(original.copy(health="Changed"))) }
        assertThrows(BackupIssue::class.java) { copy(listOf(original.copy(sha256=""))) }
        assertThrows(InterruptedIOException::class.java) {
            copyExport(planFolderExport(listOf(original)),{ active },{},{ active=false; data.inputStream() },::create)
        }
        assertTrue(files.isEmpty())
    }

    @Test fun archiveCheckerReadsTheExportAndDetectsLaterChanges() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        copy(listOf(original,original.copy(name="山.png",id=2)))
        val tree = files.map { (name,data) ->
            val uri = Uri.parse("content://export").buildUpon().appendPath(name).build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { data.toByteArray().inputStream() }
            FolderFile(uri,name,"application/octet-stream",name)
        }
        fun check() = app.checkArchiveFolder(tree.asSequence(),{true}) { _,_ -> }
        val initial = check()
        assertEquals(2,initial.verified)
        assertTrue(initial.issues.isEmpty())
        files.getValue("00002-山.png").write(27)
        assertEquals("Changed",check().issues.single().result)
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun namesAndSizeEstimatesAreBoundedBeforeTheFirstWrite() {
        val longName = "山".repeat(190)+".mp4"
        val name = planFolderExport(listOf(original.copy(name=longName))).files.single().name
        assertTrue(name.endsWith(".mp4"))
        assertTrue(name.encodeToByteArray().size < 220)
        assertThrows(BackupIssue::class.java) { copy(listOf(original,original.copy(size=Long.MAX_VALUE))) }
        assertThrows(BackupIssue::class.java) { copy(List(10001) { original }) }
        assertTrue(files.isEmpty())
    }
}
