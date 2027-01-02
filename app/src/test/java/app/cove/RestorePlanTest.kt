package app.cove

import org.junit.Assert.*
import org.junit.Test

class RestorePlanTest {
    private val row = SnapshotChoice(0,"lake.png","","","",1200L,"b".repeat(64))
    private val match = LibraryEntry(123,"content://test/123","renamed.png","image/png",row.size,
        row.sha,"",0L,"{}","{}","Verified")

    @Test fun totalIncludesEveryCopyAndOnlyPreviouslyVerifiedEntriesCanBeDeselected() {
        val choice = listOf(row,row.copy(position=1,name="lake-copy.png"),
            row.copy(position=2,name="Lake.PNG",sha="c".repeat(64)),row.copy(position=3,name="map.jpg",size=800))
        val local = listOf(match,match.copy(sha256="c".repeat(64),health="Missing"))
        val result = planRestore(choice,local,null) { "" }
        assertEquals(4400L,result.total)
        assertEquals(4,result.count)
        assertEquals(1,result.repeatedContent)
        assertEquals(1,result.repeatedNames)
        assertEquals(setOf(0,1),result.verified)
        assertNull(result.available)
        assertEquals("",result.warning)
    }

    @Test fun extremeSizesDoNotWrapAndInsufficientSpaceIsReported() {
        val plan = planRestore(listOf(row,row.copy(position=1,size=Long.MAX_VALUE)),emptyList(),10L) {
            error("Unexpected capacity check")
        }
        assertEquals(Long.MAX_VALUE,plan.total)
        assertTrue(plan.warning.isNotEmpty())
        val tooLarge = planRestore(listOf(row),emptyList(),100L) { if (it > 100L) "Not enough space" else "" }
        assertEquals("Not enough space",tooLarge.warning)
    }

    @Test fun aSimilarNameOrPartialMatchDoesNotCountAsVerified() {
        val other = listOf(match.copy(name=row.name,sha256="e".repeat(64)),match.copy(size=row.size + 1),
            match.copy(health="Changed"),match.copy(health="Unchecked"),match.copy(health="Unavailable"))
        val plan = planRestore(listOf(row),other,5000L) { "" }
        assertTrue(plan.verified.isEmpty())
        assertEquals(5000L,plan.available)
        assertEquals(Long.MAX_VALUE,restoreBytes(listOf(row.copy(size=-1))))
    }
}
