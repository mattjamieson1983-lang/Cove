package app.cove

import org.junit.Assert.*
import org.junit.Test

class RecoverySelectionTest {
    private val original = SnapshotChoice(0,"lake.jpg","","","",567L,"b".repeat(64))
    private val renamed = original.copy(name="new.jpg",position=3)
    private val noMatch = original.copy(position=2,sha="e".repeat(64))
    private val missing = LibraryEntry(123,"content://test/123","lake.jpg","image/jpeg",567L,
        original.sha,"",0L,"{}","{}","Missing")

    @Test fun onlyMissingOrChangedFilesWithMatchingContentAreCandidates() {
        val library = listOf(missing,missing.copy(health="Changed",sha256=noMatch.sha),missing.copy(size=1),
            missing.copy(sha256=""),missing.copy(health="Unavailable"),missing.copy(health="Verified"),
            missing.copy(health="Unchecked"))
        val selection = recoverySelection(listOf(renamed,noMatch),library)
        assertEquals(4,selection.requested)
        assertEquals(1,selection.noChecksum)
        assertEquals(1,selection.absent)
        assertEquals(listOf(noMatch,renamed),selection.candidates)
    }

    @Test fun duplicateContentUsesOneCopyWithOriginalNameIfPossible() {
        val selection = recoverySelection(listOf(renamed,original),listOf(missing,missing.copy(health="Changed")))
        assertEquals(2,selection.requested)
        assertEquals(0,selection.absent)
        assertEquals(listOf(original),selection.candidates)
        assertTrue(selection.additions(listOf(renamed)).isEmpty())
        assertEquals(listOf(original),selection.additions(listOf(noMatch)))
    }

    @Test fun wrongBytesOrSizeCannotBeMatchedByName() {
        val plan = recoverySelection(listOf(noMatch,original.copy(size=1)),listOf(missing))
        assertTrue(plan.candidates.isEmpty())
        assertEquals(1,plan.absent)
        assertEquals(0,recoverySelection(listOf(renamed),emptyList()).requested)
    }

    @Test fun portableReportCanSelectCopiesByContentWithoutAnExistingLibrary() {
        val report = listOf(ReportItem("new.jpg",567L,original.sha),ReportItem("another.jpg",567L,original.sha),
            ReportItem("new.jpg",900L,original.sha),ReportItem("lake.jpg",567L,""))
        val selection = reportSelection(listOf(original,renamed),report)
        assertEquals(4,selection.requested)
        assertEquals(1,selection.absent)
        assertEquals(1,selection.noChecksum)
        assertEquals(listOf(renamed),selection.candidates)
        assertTrue(selection.additions(listOf(original)).isEmpty())
    }
}
