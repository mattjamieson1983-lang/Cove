package app.cove

import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleStatusTest {
    private val app get() = RuntimeEnvironment.getApplication() as CoveApp
    private val prefs get() = app.backupPreferences
    private val manager get() = app.getSystemService(NotificationManager::class.java)!!

    @Test fun successRecordsBothCheckpointAndStatus() {
        val task = DailyTask.BACKUP
        task.failure(app, BackupIssue("No access"))
        task.success(app, "Saved") {
            putString("signature", "library-state")
            putString("lastRemote", "daily.zip")
        }
        assertEquals("library-state", prefs.getString("signature", null))
        assertEquals("daily.zip", prefs.getString("lastRemote", null))
        assertEquals("Saved", prefs.getString(task.outcome, null))
        assertFalse(prefs.contains(task.failed))
    }

    @Test fun failureIsRecordedWithoutNotificationsByDefault() {
        val task = DailyTask.BACKUP
        task.success(app,"Saved")
        val success = prefs.getLong(task.checked,0)
        assertTrue(success > 0L)
        task.failure(app,BackupIssue("Missing folder"))
        assertEquals(success,prefs.getLong(task.checked,0))
        assertTrue(prefs.contains(task.failed))
        assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(prefs.contains(DailyTask.SYNC.failed))
        task.success(app,"No changes")
        assertFalse(prefs.contains(task.failed))
    }

    @Test fun alertIsPrivateAndNotRepeatedUntilAfterSuccess() {
        Shadows.shadowOf(manager).setNotificationsEnabled(true)
        prefs.edit().putBoolean(ALERTS_ENABLED,true).commit()
        val task = DailyTask.SYNC
        task.failure(app,BackupIssue("Test-Secret-Name"))
        val alert = manager.activeNotifications.single().notification
        assertEquals(Notification.VISIBILITY_PRIVATE,alert.visibility)
        assertFalse(alert.extras.getString(Notification.EXTRA_TEXT)!!.contains("Test-Secret-Name"))
        assertEquals(ACTION_BACKUPS,Shadows.shadowOf(alert.contentIntent).savedIntent.action)
        manager.cancelAll()
        task.failure(app,BackupIssue("Another"))
        assertTrue(manager.activeNotifications.isEmpty())
        task.success(app,"All shared")
        task.failure(app,BackupIssue("New failure"))
        assertEquals(1,manager.activeNotifications.size)
        MediaSync.schedule(app,null)
        assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(prefs.contains(task.failed))
    }

    @Test fun manualRetryCanRecheckRecentFailuresButCancelledJobsDoNotReportThem() {
        val task = DailyTask.BACKUP
        prefs.edit().putString(task.key,"expired-settings").putLong(task.checked,System.currentTimeMillis()).commit()
        BackupJobs.run(app)
        assertFalse(prefs.contains(task.failed))
        BackupJobs.run(app,true) { false }
        assertFalse(prefs.contains(task.failed))
        BackupJobs.run(app,true)
        assertTrue(prefs.contains(task.failed))
        BackupJobs.schedule(app,null)
        assertFalse(prefs.contains(task.failed))
        assertFalse(prefs.contains(task.key))
    }
}
