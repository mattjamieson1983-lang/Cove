package app.cove

import android.content.Context
import android.net.Uri
import java.io.FileNotFoundException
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
class CheckHistoryTest {
    private val app get() = RuntimeEnvironment.getApplication() as CoveApp
    private val uri = "content://sample/file"
    private val original = "lake".toByteArray()
    private val sha = fingerprint(original.inputStream()).first
    private val saved = LibraryEntry(0,uri,"lake.jpg","image/jpeg",4,sha,"",1000,"{}","{}","Saved")

    private fun contents(value: String?) {
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(Uri.parse(uri)) {
            value?.byteInputStream() ?: throw FileNotFoundException()
        }
    }

    @Test fun consecutiveResultsAreGroupedAndOriginalSurvivesChanges() {
        val library = app.library
        library.importLinked(listOf(saved))
        val id = library.entries.value.single().id
        fun check(value: String?) {
            contents(value)
            library.verify(library.entries.value)
        }
        check("lake")
        check("lake")
        check("hill")
        check("hill")
        check("ocean")
        check(null)
        val rows = library.checkHistory(id)
        assertEquals(listOf("Missing","Changed","Changed","Verified"), rows.map { it.result })
        assertEquals(listOf(1L,1L,2L,2L),rows.map { it.count })
        assertEquals(4L,rows[2].observedSize)
        assertEquals(5L,rows[1].observedSize)
        assertEquals(fingerprint("hill".byteInputStream()).first,rows[2].observedSha)
        assertNull(rows.last().observedSha)
        assertEquals(sha,library.entries.value.single().sha256)
        library.verify(library.entries.value, { true })
        assertEquals(rows,library.checkHistory(id))
    }

    @Test fun repairAndReconnectionAreRecordedOnlyWhenCommitted() {
        val library = app.library
        library.importLinked(listOf(saved.copy(health="Missing",checked=1100)))
        val entry = library.entries.value.single()
        val target = saved.copy(uri="content://linked/new",health="Verified",checked=1200)
        val plan = FolderReview(listOf(entry),listOf(Reconnection(target,listOf(entry))),emptyList(),0,0)
        library.applyFolderReview(plan,false)
        assertThrows(BackupIssue::class.java) { library.applyFolderReview(plan,false) }
        val stale = entry.copy(checked=0)
        library.verify(listOf(stale))
        assertEquals(listOf("Reconnected","Missing"),library.checkHistory(entry.id).map { it.result })
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(Uri.parse(target.uri)) {
            "new".byteInputStream()
        }
        library.verify(library.entries.value)
        val changed = library.entries.value.single()
        val replacement = RestoredMedia(SavedFile("content://repair/1","lake.jpg","image/jpeg"),JSONObject(),4,sha)
        library.repairBatch(listOf(replacement),mapOf(sha to listOf(changed)))
        assertEquals(listOf("Repaired","Changed","Reconnected","Missing"),
            library.checkHistory(entry.id).map { it.result })
    }

    @Test fun upgradingFromFivePreservesTheLastResultAndNoOlderHistoryIsInvented() {
        Downloads(app).use { store ->
            store.library.importLinked(listOf(saved.copy(health="Changed",checked=2300), saved.copy(uri="content://sample/2")))
        }
        app.openOrCreateDatabase("downloads.db",Context.MODE_PRIVATE,null).use { db ->
            db.execSQL("DROP TABLE file_checks")
            db.version = 5
        }
        Downloads(app).use { store ->
            val library = store.library
            assertEquals(2,library.entries.value.size)
            assertTrue(library.checkHistory(library.entries.value.first().id).isEmpty())
            val past = library.checkHistory(library.entries.value.last().id).single()
            assertEquals(FileCheck("Changed",2300,2300,1,null,null),past)
        }
    }

    @Test fun baselineAndRetentionFollowTheLibraryEntry() {
        val library = app.library
        library.importLinked(listOf(saved.copy(sha256="",size=0,health="Unchecked")))
        val id = library.entries.value.single().id
        contents("lake")
        library.verify(library.entries.value)
        assertEquals("Baseline",library.checkHistory(id).single().result)
        repeat(CHECK_HISTORY_LIMIT + 3) { i ->
            contents("change$i")
            library.verify(library.entries.value)
        }
        assertEquals(CHECK_HISTORY_LIMIT,library.checkHistory(id).size)
        library.removeEntries(setOf(id))
        assertTrue(library.checkHistory(id).isEmpty())
    }
}
