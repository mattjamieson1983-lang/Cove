package app.cove

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.core.content.edit

// AndroidX edit(commit = true) discards the result. A failed durable write must fail the operation.
@android.annotation.SuppressLint("UseKtx")
internal inline fun SharedPreferences.commitChecked(changes: SharedPreferences.Editor.() -> Unit) {
    val editor = edit()
    editor.changes()
    check(editor.commit())
}

internal const val ACTION_BACKUPS = "app.cove.gallery.OPEN_BACKUPS"
internal const val ALERTS_ENABLED = "failureAlerts"
private const val ALERT_CHANNEL = "backup-issues"

internal enum class DailyTask(
    val title: String, val key: String, val outcome: String, val checked: String, val notification: Int
) {
    BACKUP("Daily backup", "schedule", "outcome", "lastCheck", 83),
    SYNC("Daily sync", "syncSchedule", "syncOutcome", "syncTime", 84);

    val failed get() = key + "FailedAt"

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(notification)
    }

    fun success(app: CoveApp, message: String, extra: SharedPreferences.Editor.() -> Unit = {}) {
        app.backupPreferences.edit {
            extra()
            putLong(checked, System.currentTimeMillis())
            putString(outcome, message)
            remove(failed)
        }
        clear(app)
    }

    fun failure(app: CoveApp, error: Exception) {
        val prefs = app.backupPreferences
        val first = !prefs.contains(failed)
        prefs.edit {
            putLong(failed,System.currentTimeMillis())
            putString(outcome,error.backupMessage())
        }
        if (!first || !prefs.getBoolean(ALERTS_ENABLED,false)) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        // Keep paths, remote addresses, names and exception details out of notifications.
        val intent = Intent(app,MainActivity::class.java).setAction(ACTION_BACKUPS)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(app,notification,intent,PendingIntent.FLAG_IMMUTABLE)
        val notice = NotificationCompat.Builder(app,ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle("$title needs attention")
            .setContentText("Open Cove to review the last check and retry.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open).setOnlyAlertOnce(true).setAutoCancel(true).build()
        runCatching {
            manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Backup and sync issues",
                NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(notification,notice)
        }
    }
}
