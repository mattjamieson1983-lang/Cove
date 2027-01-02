package app.cove

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PortableReportTest {
    private fun file(name: String) = FolderFile(Uri.parse("content://test/$name"),name,"image/jpeg")
    private val bytes = "picture".toByteArray()
    private val sha = fingerprint(bytes.inputStream()).first
    private val original = LibraryEntry(1,"content://old/secret","old.jpg","image/jpeg",bytes.size.toLong(),
        sha,"",123,"{}","{}","Verified")
    private fun roundTrip(rows: List<LibraryEntry>, details: Boolean = true): List<ReportItem> {
        val output = ByteArrayOutputStream()
        writeLibraryReport(output,rows,ReportFormat.JSON,details)
        return parseFileReport(output.toByteArray().inputStream()) { true }
    }

    @Test fun exportSelectsOnlyMatchingBackupBytesAndNeverUsesTheReportPath() {
        val rows = roundTrip(listOf(original.copy(name="../elsewhere.jpg"),original.copy(id=2,name="new.jpg"),
            original.copy(id=3,sha256=""),original.copy(id=4,size=original.size+8)))
        val first = SnapshotChoice(0,"other.jpg","","","",original.size,sha)
        val exact = first.copy(position=1,name="new.jpg")
        val result = reportSelection(listOf(first,exact),rows)
        assertEquals(4,result.requested)
        assertEquals(1,result.absent)
        assertEquals(1,result.noChecksum)
        assertEquals(listOf(exact),result.additions(emptyList()))
        assertTrue(result.additions(listOf(first)).isEmpty())
    }

    @Test fun matchesRenamedFilesAndRetainsAllReportEntries() {
        val rows = roundTrip(listOf(original,original.copy(id=2,name="new.jpg"),original.copy(id=3,sha256=""),
            original.copy(id=4,sha256="0".repeat(64))))
        val files = sequenceOf(file("new.jpg"),file("unreadable.jpg"),file("old.jpg"))
        val opened = mutableListOf<String>()
        val result = compareReport(rows,files,{true},{}) {
            opened.add(it.name)
            when (it.name) {
                "unreadable.jpg" -> throw IOException()
                "old.jpg" -> "changed".byteInputStream()
                else -> bytes.inputStream()
            }
        }
        assertEquals(3,opened.size)
        assertEquals(3,result.scanned)
        assertEquals(1,result.inaccessible)
        assertEquals(1,result.renamed)
        assertEquals(2,result.matches)
        assertEquals(listOf("new.jpg","new.jpg",null,null),result.rows.map { it.found })
        assertEquals(listOf("No recorded checksum","No match found"),result.issues.map { it.status })
    }

    @Test fun prefersExactNamesAndRequiresSizeEvenForMatchingDigests() {
        val rows = roundTrip(listOf(original,original.copy(id=2,size=original.size+1)),false)
        val result = compareReport(rows,sequenceOf(file("renamed.jpg"),file("old.jpg")),{true},{}) { bytes.inputStream() }
        assertEquals("old.jpg",result.rows.first().found)
        assertEquals(0,result.renamed)
        assertEquals(1,result.issues.size)
    }

    @Test fun ignoresTheReportedPathAndNeverFollowsLinks() {
        val rows = roundTrip(listOf(original.copy(name="../../other.png")))
        val result = compareReport(rows,sequenceOf(file("photo.jpg")),{true},{}) {
            assertEquals("content://test/photo.jpg",it.uri.toString())
            bytes.inputStream()
        }
        assertEquals("photo.jpg",result.rows.single().found)
    }

    @Test fun missingChecksumsDoNotTriggerMediaReads() {
        val unknown = roundTrip(listOf(original.copy(sha256="")))
        val result = compareReport(unknown,sequenceOf(file("old.jpg")),{ true },{}) {
            error("Must not read a file without a comparison target")
        }
        assertEquals(0,result.scanned)
        assertEquals(0,result.matches)
        assertEquals("No recorded checksum",result.issues.single().status)
    }

    @Test fun stoppingDuringAReadNeverReturnsAPartialComparison() {
        val rows = roundTrip(listOf(original))
        var running = true
        assertThrows(InterruptedIOException::class.java) {
            compareReport(rows,sequenceOf(file("old.jpg")),{ running },{}) {
                running = false
                bytes.inputStream()
            }
        }
        val failedListing = sequence {
            yield(file("old.jpg"))
            throw BackupIssue("Incomplete listing")
        }
        assertThrows(BackupIssue::class.java) {
            compareReport(rows,failedListing,{ true },{}) { bytes.inputStream() }
        }
    }

    @Test fun rejectsMalformedAndUnknownReportsAndDuplicateFields() {
        val row = """{"name":"a","sha256":"$sha","sizeBytes":7}"""
        val json = """{"schema":1,"items":[$row]}"""
        for (bad in listOf(json.replace("schema","fake"),json.replace(sha,"x"),json.replace(":7",":-1"),
            json.replace(":7",":1.5"),json.replace("]","],\"schema\":1"),json + "{}",json.dropLast(1))) {
            assertThrows(BackupIssue::class.java) { parseFileReport(bad.byteInputStream()) { true } }
        }
        assertThrows(InterruptedIOException::class.java) { parseFileReport(json.byteInputStream()) { false } }
        assertThrows(InterruptedIOException::class.java) {
            compareReport(roundTrip(listOf(original)),sequenceOf(file("a")),{ false },{}) { bytes.inputStream() }
        }
    }
}
