package app.cove

import android.Manifest
import android.app.NotificationManager
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ScheduleSummary(app: CoveApp, retry: (DailyTask) -> Unit) {
    val prefs = remember { app.backupPreferences }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun alerts(enabled: Boolean) {
        prefs.edit { putBoolean(ALERTS_ENABLED,enabled) }
        if (!enabled) DailyTask.entries.forEach { it.clear(app) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        alerts(granted)
        if (!granted) app.message("Allow notifications in Android settings for failure alerts.")
    }
    val notifications = app.getSystemService(NotificationManager::class.java)
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val tasks = remember(revision) { DailyTask.entries.filter { prefs.contains(it.key) } }
    Surface(shape = softCorners,color = colors.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            tasks.forEach { task ->
                val failure = prefs.getLong(task.failed,0)
                val success = prefs.getLong(task.checked,0)
                Text(task.title, style = MaterialTheme.typography.titleMedium)
                if (task == DailyTask.BACKUP && prefs.getBoolean(DAILY_MEDIA_ENABLED,false))
                    Text("Includes media verification",color = colors.onSurfaceVariant,style = MaterialTheme.typography.bodySmall)
                if (failure > 0) Text("Failed · " + date.format(Date(failure)),color = colors.error)
                if (success > 0) Text("Last successful check · " + date.format(Date(success)),
                    color = colors.onSurfaceVariant,style = MaterialTheme.typography.bodySmall)
                Text(prefs.getString(task.outcome,null).orEmpty(),style = MaterialTheme.typography.bodyMedium)
                if (failure > 0) TextButton({ retry(task) }) {
                    Text(if (task == DailyTask.SYNC) "Retry daily sync" else "Retry daily backup")
                }
                HorizontalDivider()
            }
            AppearanceSwitch("Failure alerts", "Notify once per issue without file names or links",
                prefs.getBoolean(ALERTS_ENABLED,false)) { enabled ->
                when {
                    !enabled || notifications?.areNotificationsEnabled() == true -> alerts(enabled)
                    Build.VERSION.SDK_INT >= 33 -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else -> app.message("Allow notifications in Android settings for failure alerts.")
                }
            }
        }
    }
}
