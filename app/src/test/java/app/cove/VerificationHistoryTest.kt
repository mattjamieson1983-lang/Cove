package app.cove

import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class VerificationHistoryTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("history-test",0)
    private val history = VerificationHistory
    private fun runCheck(active: Boolean=true, check: () -> Int): Int =
        history.track(prefs,CheckKind.ZIP,{ active },{ start,count ->
            start.copy(result=CheckResult.PASSED,checked=count,total=count)
        },check)

    @Test fun keepsBoundedNewestFirstSummariesWithoutOverwritingOtherSettings() {
        prefs.edit().putString(MEDIA_CURSOR,"cursor").commit()
        repeat(35) { count -> assertEquals(count,runCheck { count }) }
        assertEquals((34 downTo 5).toList(),history.read(prefs).map { it.checked })
        assertTrue(history.clear(prefs))
        assertTrue(history.read(prefs).isEmpty())
        assertEquals("cursor",prefs.getString(MEDIA_CURSOR,null))
    }

    @Test fun stoppedAndFailedChecksDoNotLeakFaultMessages() {
        val error = BackupIssue("private-location")
        assertSame(error,assertThrows(BackupIssue::class.java) { runCheck { throw error } })
        assertThrows(InterruptedIOException::class.java) { runCheck(false) { throw InterruptedIOException() } }
        assertEquals(listOf(CheckResult.STOPPED,CheckResult.FAILED),history.read(prefs).map { it.result })
        assertFalse(prefs.all.toString().contains("private-location"))
    }

    @Test fun startRecordIsDurableAndClearedChecksStayCleared() {
        runCheck {
            assertEquals(CheckResult.UNFINISHED,history.read(prefs).single().result)
            assertTrue(history.clear(prefs))
            5
        }
        assertTrue(history.read(prefs).isEmpty())
    }

    @Test fun unreadableHistoryDoesNotPreventFutureChecks() {
        prefs.edit().putString("backupVerificationHistory","garbage").commit()
        assertTrue(history.read(prefs).isEmpty())
        runCheck { 47 }
        assertEquals(47,history.read(prefs).single().total)
    }
}
