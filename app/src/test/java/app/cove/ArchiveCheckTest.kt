package app.cove

import android.net.Uri
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveCheckTest {
    private val app get() = RuntimeEnvironment.getApplication() as CoveApp
    private val opened = mutableListOf<String>()
    private fun hash(content: String) = fingerprint(content.byteInputStream()).first
    private fun file(path: String, content: String?): FolderFile {
        val uri = Uri.parse("content://archive").buildUpon().appendPath(path).build()
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            opened.add(path)
            content?.byteInputStream() ?: throw FileNotFoundException()
        }
        return FolderFile(uri,path.substringAfterLast('/'),"application/octet-stream",path)
    }
    private fun inspect(vararg files: FolderFile) = app.checkArchiveFolder(files.asSequence(),{ true }) { _,_ -> }

    @Test fun mediaAndSidecarsAreVerifiedAndExtrasAreNeverOpened() {
        val paths = listOf("media/Lake at dawn.mp4","thumbnails/山.jpg","subtitles/watch.vtt","metadata.json","description.txt","source.json")
        val checks = paths.joinToString("\r\n") { hash(it).uppercase() + "  " + it }
        val files = paths.map { file(it,it) }
        val result = inspect(file("SHA256SUMS",checks),*files.toTypedArray(),file("notes.txt","extra"))
        assertEquals(6,result.verified)
        assertEquals(paths.sumOf { it.toByteArray().size.toLong() },result.bytes)
        assertEquals(0,result.failed)
        assertEquals(1,result.extras)
        assertEquals("notes.txt",result.issues.single().path)
        assertEquals(listOf("SHA256SUMS") + paths,opened)
        assertTrue(app.library.entries.value.isEmpty())
    }

    @Test fun distinguishFailedChecksFromExtraFiles() {
        val sha = hash("test")
        val checks = "$sha *a\n$sha  b\n$sha  c\n$sha  d"
        val result = inspect(file("SHA256SUMS.bin",checks),file("a","test"),file("b","edit"),
            file("d",null),file("more","more"))
        assertEquals(1,result.verified)
        assertEquals(3,result.failed)
        assertEquals(listOf("Changed","Missing","Unreadable","Unlisted"),result.issues.map { it.result })
        assertFalse(opened.contains("more"))
    }

    @Test fun ambiguousListsAndUnsafePathsAreRejectedBeforeOpeningMedia() {
        val sha = hash("test")
        for (path in listOf("../x","a/../b","/absolute","./file","a//b","a\\b","a/\u0000b","https://source","SHA256SUMS")) {
            assertThrows(BackupIssue::class.java) { inspect(file("SHA256SUMS","$sha  $path")) }
        }
        assertThrows(BackupIssue::class.java) { inspect(file("SHA256SUMS","$sha  file\n$sha  file")) }
        assertThrows(BackupIssue::class.java) { inspect(file("SHA256SUMS","bad")) }
        assertThrows(BackupIssue::class.java) { inspect(file("SHA256SUMS","$sha  file"),file("file","a"),file("file","b")) }
        assertThrows(BackupIssue::class.java) { inspect(file("other.txt","")) }
        assertTrue(opened.all { it == "SHA256SUMS" })
    }

    @Test fun manifestSizeAndCancellationAreBounded() {
        assertThrows(BackupIssue::class.java) { readChecksums(ByteArray(4*1024*1024+1).inputStream()) { true } }
        assertThrows(InterruptedIOException::class.java) { readChecksums("".byteInputStream()) { false } }
        val manifest = file("SHA256SUMS",hash("test")+"  file")
        var active = true
        assertThrows(InterruptedIOException::class.java) {
            app.checkArchiveFolder(sequenceOf(manifest,file("file","test")),{active}) { _,_ -> active = false }
        }
    }
}
